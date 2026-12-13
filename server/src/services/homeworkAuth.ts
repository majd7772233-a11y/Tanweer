import { UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse } from '../lib/response';
import { Role, normalizeRole } from '../lib/roles';

export const UNIVERSAL_QUESTION_TYPES = new Set([
  'TRUE_FALSE',
  'FILL_BLANK',
  'MCQ',
  'MATCHING',
  'ORDERING',
]);

export const SUBJECT_RESTRICTED_QUESTION_TYPES: Record<string, string[]> = {
  TRANSLATION: ['english'],
  HISTORY_DATE: ['geography', 'history', 'social'],
  QURAN_MEANING: ['quran'],
  HADITH_MEANING: ['islamic'],
};

export const ALL_QUESTION_TYPES = new Set([
  ...UNIVERSAL_QUESTION_TYPES,
  ...Object.keys(SUBJECT_RESTRICTED_QUESTION_TYPES),
]);

export const HOMEWORK_KINDS = new Set(['INTERACTIVE', 'IMAGE', 'NOTEBOOK', 'HYBRID']);
export const HOMEWORK_STATUSES = new Set(['DRAFT', 'SCHEDULED', 'PUBLISHED', 'CLOSED', 'ARCHIVED']);
export const RESULT_VISIBILITY_MODES = new Set(['IMMEDIATE', 'AFTER_REVIEW', 'AFTER_CLOSE']);

export function canonicalSubjectId(subjectId: string): string {
  const trimmed = (subjectId || '').trim().toLowerCase();
  if (trimmed.startsWith('sub_')) return trimmed.slice(4);
  return trimmed;
}

export function isQuestionTypeAllowedForSubject(questionType: string, subjectId: string): boolean {
  const normalizedType = (questionType || '').trim().toUpperCase();
  if (UNIVERSAL_QUESTION_TYPES.has(normalizedType)) return true;
  const allowedSubjects = SUBJECT_RESTRICTED_QUESTION_TYPES[normalizedType];
  if (!allowedSubjects) return false;
  return allowedSubjects.includes(canonicalSubjectId(subjectId));
}

export function getAllowedQuestionTypesForSubject(subjectId: string): string[] {
  const result = Array.from(UNIVERSAL_QUESTION_TYPES);
  const canonical = canonicalSubjectId(subjectId);
  for (const [qType, subjects] of Object.entries(SUBJECT_RESTRICTED_QUESTION_TYPES)) {
    if (subjects.includes(canonical)) {
      result.push(qType);
    }
  }
  return result;
}

export interface TeacherScopeResult {
  authorized: boolean;
  isAdminOverride: boolean;
  actorRole: Role;
  response?: Response;
}

export interface LiveTeacherAssignment {
  groupId: string;
  groupName: string;
  gradeId: number | null;
  sectionId: string | null;
  subjectId: string;
  subjectName: string;
  subjectIcon: string;
  colorHex: string;
  allowedQuestionTypes: string[];
}

export async function isLiveActiveUser(userId: string, db: D1Database): Promise<{ ok: boolean; role: Role }> {
  const row = await db.prepare(
    `SELECT role, COALESCE(status, 'ACTIVE') AS status FROM users WHERE id = ? LIMIT 1`
  ).bind(userId).first<{ role: string; status: string }>();

  if (!row || (row.status || 'ACTIVE').toUpperCase() !== 'ACTIVE') {
    return { ok: false, role: Role.STUDENT };
  }
  return { ok: true, role: normalizeRole(row.role) };
}

export async function verifyActiveStudentMember(
  user: UserContext,
  groupId: string,
  db: D1Database
): Promise<Response | null> {
  const liveUser = await isLiveActiveUser(user.userId, db);
  if (!liveUser.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  if (liveUser.role !== Role.STUDENT) {
    return errorResponse('FORBIDDEN_STUDENT_ONLY', 'هذه الخدمة مخصصة لحسابات الطلاب فقط.', 403);
  }
  const member = await db.prepare(
    `SELECT role, status FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' LIMIT 1`
  ).bind(groupId, user.userId).first<{ role: string; status: string }>();
  if (!member) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'يجب أن تكون عضواً نشطاً في هذه الشعبة للوصول إلى واجباتها.', 403);
  }
  return null;
}

export async function authorizeTeacherForSubject(
  user: UserContext,
  groupId: string,
  subjectId: string,
  db: D1Database,
  options: { allowAdminOverride?: boolean; auditAction?: string; targetId?: string } = {}
): Promise<TeacherScopeResult> {
  const liveUser = await isLiveActiveUser(user.userId, db);
  if (!liveUser.ok) {
    return {
      authorized: false,
      isAdminOverride: false,
      actorRole: liveUser.role,
      response: errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403),
    };
  }

  // Plain moderators and students NEVER hold teacher homework authority
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return {
      authorized: false,
      isAdminOverride: false,
      actorRole: liveUser.role,
      response: errorResponse(
        'FORBIDDEN_TEACHER_ONLY',
        'إنشاء الواجبات وإدارتها وتصحيحها مقتصر على المعلمين المعيّنين للمادة والشعبة فقط.',
        403
      ),
    };
  }

  if (liveUser.role === Role.ADMIN || liveUser.role === Role.SYSTEM_OWNER) {
    if (!options.allowAdminOverride) {
      return {
        authorized: false,
        isAdminOverride: false,
        actorRole: liveUser.role,
        response: errorResponse(
          'FORBIDDEN_TEACHER_ASSIGNMENT_REQUIRED',
          'يتطلب هذا الإجراء وجود إسناد تدريس مباشر للمادة والشعبة.',
          403
        ),
      };
    }

    if (options.auditAction) {
      try {
        await db.prepare(
          `INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?)`
        ).bind(
          generateId('audit'),
          options.auditAction,
          user.userId,
          liveUser.role,
          null,
          JSON.stringify({ groupId, subjectId, targetId: options.targetId || null, adminOverride: true }),
          Date.now()
        ).run();
      } catch {
        // Ignore if audit log table absent in minimal mock tests
      }
    }

    return { authorized: true, isAdminOverride: true, actorRole: liveUser.role };
  }

  // Live group membership + live teacher_assignments verification
  const member = await db.prepare(
    `SELECT role, status FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' LIMIT 1`
  ).bind(groupId, user.userId).first<{ role: string; status: string }>();

  if (!member) {
    return {
      authorized: false,
      isAdminOverride: false,
      actorRole: liveUser.role,
      response: errorResponse(
        'FORBIDDEN_NOT_GROUP_TEACHER',
        'لست عضواً نشطاً في هذه الشعبة ولا تملك صلاحية إدارة واجباتها.',
        403
      ),
    };
  }

  const assignment = await db.prepare(
    `SELECT id FROM teacher_assignments
     WHERE teacher_id = ? AND group_id = ? AND (subject_id = ? OR LOWER(subject_id) = ?)
     LIMIT 1`
  ).bind(user.userId, groupId, subjectId, canonicalSubjectId(subjectId)).first<{ id: string }>();

  if (!assignment) {
    return {
      authorized: false,
      isAdminOverride: false,
      actorRole: liveUser.role,
      response: errorResponse(
        'FORBIDDEN_UNASSIGNED_SUBJECT',
        'هذه الشعبة أو المادة ليست ضمن نطاق تدريسِك المعتمد (teacher_assignments).',
        403
      ),
    };
  }

  return { authorized: true, isAdminOverride: false, actorRole: liveUser.role };
}

export async function authorizeTeacherAccessAnySubjectInGroup(
  user: UserContext,
  groupId: string,
  db: D1Database
): Promise<boolean> {
  const liveUser = await isLiveActiveUser(user.userId, db);
  if (!liveUser.ok) return false;
  if (liveUser.role === Role.ADMIN || liveUser.role === Role.SYSTEM_OWNER) return true;
  if (liveUser.role !== Role.TEACHER) return false;

  const row = await db.prepare(
    `SELECT 1 AS ok
     FROM teacher_assignments ta
     JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE'
     WHERE ta.teacher_id = ? AND ta.group_id = ?
     LIMIT 1`
  ).bind(user.userId, groupId).first<{ ok: number }>();
  return !!row;
}

export async function getTeacherAssignments(
  user: UserContext,
  db: D1Database
): Promise<LiveTeacherAssignment[]> {
  const liveUser = await isLiveActiveUser(user.userId, db);
  if (!liveUser.ok || liveUser.role !== Role.TEACHER) return [];

  const rows = await db.prepare(
    `SELECT ta.group_id,
            COALESCE(g.name, ta.group_id) AS group_name,
            gs.grade_id,
            gs.section_id,
            ta.subject_id,
            COALESCE(s.name_ar, ta.subject_id) AS subject_name,
            COALESCE(s.icon, '📚') AS subject_icon,
            COALESCE(s.color_hex, '#00E5FF') AS color_hex
     FROM teacher_assignments ta
     JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE'
     LEFT JOIN groups g ON g.id = ta.group_id
     LEFT JOIN group_sections gs ON gs.group_id = ta.group_id
     LEFT JOIN subjects s ON s.id = ta.subject_id
     WHERE ta.teacher_id = ?
     ORDER BY g.name COLLATE NOCASE ASC, s.name_ar COLLATE NOCASE ASC`
  ).bind(user.userId).all<{
    group_id: string;
    group_name: string;
    grade_id: number | null;
    section_id: string | null;
    subject_id: string;
    subject_name: string;
    subject_icon: string;
    color_hex: string;
  }>();

  return (rows.results || []).map(row => ({
    groupId: row.group_id,
    groupName: row.group_name,
    gradeId: row.grade_id ?? null,
    sectionId: row.section_id ?? null,
    subjectId: row.subject_id,
    subjectName: row.subject_name,
    subjectIcon: row.subject_icon,
    colorHex: row.color_hex,
    allowedQuestionTypes: getAllowedQuestionTypesForSubject(row.subject_id),
  }));
}
