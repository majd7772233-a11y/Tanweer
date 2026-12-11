import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  authorizeTeacherForSubject,
  getAllowedQuestionTypesForSubject,
  verifyActiveStudentMember,
  isQuestionTypeAllowedForSubject,
} from '../src/services/homeworkAuth';
import {
  handleCreateHomeworkV2,
  handleGetTeacherAssignments,
  handleGetTeacherHomeworkDetail,
  handlePublishHomeworkV2,
} from '../src/services/homeworkV2Teacher';
import {
  handleGetStudentHomeworkDetailV2,
  handleGetStudentHomeworksV2,
  handleStartOrResumeAttemptV2,
} from '../src/services/homeworkV2Student';

interface UserRecord {
  id: string;
  role: string;
  status: string;
  full_name: string;
  phone_number: string;
}

class RbacTypesDb {
  users: Record<string, UserRecord> = {
    t_math_eng: { id: 't_math_eng', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. خالد', phone_number: '7710001' },
    t_other: { id: 't_other', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. سليم', phone_number: '7710002' },
    t_disabled: { id: 't_disabled', role: 'TEACHER', status: 'DISABLED', full_name: 'أ. معطل', phone_number: '7710003' },
    mod_1: { id: 'mod_1', role: 'MODERATOR', status: 'ACTIVE', full_name: 'مشرف الشعبة', phone_number: '7710004' },
    stu_1: { id: 'stu_1', role: 'STUDENT', status: 'ACTIVE', full_name: 'طالب مجتهد', phone_number: '7710005' },
    admin_1: { id: 'admin_1', role: 'ADMIN', status: 'ACTIVE', full_name: 'مدير النظام', phone_number: '7710006' },
  };

  groupMembers: Array<{ group_id: string; user_id: string; role: string; status: string }> = [
    { group_id: 'class_10_A', user_id: 't_math_eng', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 't_other', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 't_disabled', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 'mod_1', role: 'MODERATOR', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 'stu_1', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 'admin_1', role: 'ADMIN', status: 'ACTIVE' },
    // Teacher assigned to class_10_B in teacher_assignments, but membership revoked!
    { group_id: 'class_10_B', user_id: 't_math_eng', role: 'TEACHER', status: 'REMOVED' },
  ];

  teacherAssignments: Array<{ id: string; teacher_id: string; group_id: string; subject_id: string }> = [
    { id: 'ta_1', teacher_id: 't_math_eng', group_id: 'class_10_A', subject_id: 'sub_math' },
    { id: 'ta_2', teacher_id: 't_math_eng', group_id: 'class_10_A', subject_id: 'sub_english' },
    { id: 'ta_3', teacher_id: 't_math_eng', group_id: 'class_10_B', subject_id: 'sub_math' },
    { id: 'ta_4', teacher_id: 't_other', group_id: 'class_10_A', subject_id: 'sub_quran' },
  ];

  subjects: Record<string, { id: string; name_ar: string; icon: string; color_hex: string }> = {
    sub_math: { id: 'sub_math', name_ar: 'الرياضيات', icon: '📐', color_hex: '#00E5FF' },
    sub_english: { id: 'sub_english', name_ar: 'اللغة الإنجليزية', icon: '🇬🇧', color_hex: '#FF9100' },
    sub_quran: { id: 'sub_quran', name_ar: 'القرآن الكريم', icon: '📖', color_hex: '#00E676' },
  };

  groups: Record<string, { id: string; name: string }> = {
    class_10_A: { id: 'class_10_A', name: 'العاشر أ' },
    class_10_B: { id: 'class_10_B', name: 'العاشر ب' },
  };

  homeworks: any[] = [];
  homeworkVersions: any[] = [];
  homeworkQuestions: any[] = [];
  homeworkQuestionOptions: any[] = [];
  homeworkQuestionKeys: any[] = [];
  homeworkAttempts: any[] = [];
  homeworkProgress: any[] = [];
  auditLogs: any[] = [];
  notifications: any[] = [];

  prepare(sql: string) {
    const normalized = sql.replace(/\s+/g, ' ').trim();
    const upper = normalized.toUpperCase();
    let values: unknown[] = [];

    const stmt = {
      bind: (...args: unknown[]) => {
        values = args;
        return stmt;
      },
      first: async <T = any>(): Promise<T | null> => {
        if (upper.includes('FROM USERS WHERE ID = ?')) {
          const u = this.users[String(values[0])];
          return (u ? { role: u.role, status: u.status } : null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE GROUP_ID = ? AND USER_ID = ?')) {
          const [gid, uid] = values.map(String);
          const m = this.groupMembers.find(x => x.group_id === gid && x.user_id === uid && x.status === 'ACTIVE');
          return (m ? { role: m.role, status: m.status } : null) as T | null;
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS WHERE TEACHER_ID = ? AND GROUP_ID = ?')) {
          const [tid, gid, subId, canon] = values.map(String);
          const found = this.teacherAssignments.find(
            a => a.teacher_id === tid && a.group_id === gid && (a.subject_id === subId || a.subject_id.replace(/^sub_/, '').toLowerCase() === canon)
          );
          return (found ? { id: found.id } : null) as T | null;
        }
        if (upper.startsWith('SELECT ID FROM HOMEWORKS WHERE ID = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[0]));
          return (hw ? { id: hw.id } : null) as T | null;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORKS WHERE ID = ?')) {
          return (this.homeworks.find(h => h.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ?')) {
          return (this.homeworkVersions.find(v => v.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORKS H') && upper.includes('WHERE H.ID = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[0]));
          if (!hw) return null;
          return {
            ...hw,
            subject_name: this.subjects[hw.subject_id]?.name_ar || hw.subject_id,
            subject_icon: this.subjects[hw.subject_id]?.icon || '📝',
            color_hex: this.subjects[hw.subject_id]?.color_hex || '#00E5FF',
            group_name: this.groups[hw.group_id]?.name || hw.group_id,
          } as T;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_QUESTION_KEYS WHERE QUESTION_ID = ?')) {
          return (this.homeworkQuestionKeys.find(k => k.question_id === String(values[0])) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM HOMEWORK_ATTEMPTS')) {
          const cnt = this.homeworkAttempts.filter(a => a.homework_id === String(values[0])).length;
          return { cnt } as T;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM HOMEWORK_QUESTIONS')) {
          const [hwId, vId] = values;
          const cnt = this.homeworkQuestions.filter(
            q => q.homework_id === hwId && (!vId || q.version_id === vId)
          ).length;
          return { cnt } as T;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_STUDENT_PROGRESS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          return (this.homeworkProgress.find(
            p => p.homework_id === String(values[0]) && p.student_id === String(values[1])
          ) || null) as T | null;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND STATUS =')) {
          return (this.homeworkAttempts.find(
            a => a.homework_id === String(values[0]) && a.student_id === String(values[1]) && a.status === 'IN_PROGRESS'
          ) || null) as T | null;
        }
        return null;
      },
      all: async <T = any>(): Promise<{ results: T[] }> => {
        if (upper.includes('FROM TEACHER_ASSIGNMENTS TA')) {
          const tid = String(values[0]);
          const results = this.teacherAssignments
            .filter(a => a.teacher_id === tid)
            .filter(a => this.groupMembers.some(m => m.group_id === a.group_id && m.user_id === tid && m.status === 'ACTIVE'))
            .map(a => ({
              group_id: a.group_id,
              group_name: this.groups[a.group_id]?.name || a.group_id,
              grade_id: 10,
              section_id: a.group_id.endsWith('B') ? 'B' : 'A',
              subject_id: a.subject_id,
              subject_name: this.subjects[a.subject_id]?.name_ar || a.subject_id,
              subject_icon: this.subjects[a.subject_id]?.icon || '📚',
              color_hex: this.subjects[a.subject_id]?.color_hex || '#00E5FF',
            }));
          return { results: results as T[] };
        }
        if (upper.includes('FROM GROUP_MEMBERS GM JOIN USERS U ON U.ID = GM.USER_ID')) {
          const gid = String(values[0]);
          const results = this.groupMembers
            .filter(m => m.group_id === gid && m.status === 'ACTIVE')
            .filter(m => {
              const u = this.users[m.user_id];
              return u && u.status === 'ACTIVE' && (u.role === 'STUDENT' || u.role === 'MEMBER');
            })
            .map(m => ({ user_id: m.user_id }));
          return { results: results as T[] };
        }
        if (upper.includes('FROM HOMEWORKS H') && upper.includes('WHERE H.GROUP_ID = ?')) {
          const gid = String(values[0]);
          const rows = this.homeworks
            .filter(h => h.group_id === gid && (h.status === 'PUBLISHED' || h.status === 'CLOSED'))
            .map(h => ({
              ...h,
              subject_name: this.subjects[h.subject_id]?.name_ar || h.subject_id,
              subject_icon: this.subjects[h.subject_id]?.icon || '📝',
              color_hex: this.subjects[h.subject_id]?.color_hex || '#00E5FF',
              question_count: this.homeworkQuestions.filter(
                q => q.homework_id === h.id && (!h.published_version_id || q.version_id === h.published_version_id)
              ).length,
            }));
          return { results: rows as T[] };
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_STUDENT_PROGRESS WHERE GROUP_ID = ? AND STUDENT_ID = ?')) {
          return {
            results: this.homeworkProgress.filter(
              p => p.group_id === String(values[0]) && p.student_id === String(values[1])
            ) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTIONS')) {
          const hwId = String(values[0]);
          const vId = values[1] ? String(values[1]) : null;
          const rows = this.homeworkQuestions
            .filter(q => q.homework_id === hwId && (!vId || q.version_id === vId))
            .sort((a, b) => a.sort_order - b.sort_order);
          return { results: rows as T[] };
        }
        if (upper.includes('FROM HOMEWORK_QUESTION_OPTIONS')) {
          const qId = String(values[0]);
          const rows = this.homeworkQuestionOptions
            .filter(o => o.question_id === qId)
            .sort((a, b) => a.sort_order - b.sort_order);
          return { results: rows as T[] };
        }
        if (upper.startsWith('SELECT ATTEMPT_NUMBER, STATUS FROM HOMEWORK_ATTEMPTS')) {
          const rows = this.homeworkAttempts
            .filter(a => a.homework_id === String(values[0]) && a.student_id === String(values[1]))
            .map(a => ({ attempt_number: a.attempt_number, status: a.status }));
          return { results: rows as T[] };
        }
        return { results: [] };
      },
      run: async () => {
        if (upper.startsWith('INSERT INTO ROLE_AUDIT_LOG')) {
          this.auditLogs.push({ action: values[1], actorId: values[2], details: values[5] });
        } else if (upper.startsWith('INSERT INTO HOMEWORKS')) {
          this.homeworks.push({
            id: values[0],
            group_id: values[1],
            study_date: values[2],
            due_date: values[3],
            subject_id: values[4],
            title: values[5],
            details: values[6],
            page_numbers: values[7],
            question_numbers: values[8],
            task_type: 'HOMEWORK',
            media_urls: values[9],
            is_official: 1,
            created_by: values[10],
            created_at: values[11],
            homework_mode: 'V2',
            kind: values[12],
            status: 'DRAFT',
            available_from: values[13],
            due_at: values[14],
            duration_minutes: values[15],
            max_attempts: values[16],
            allow_retry: values[17],
            allow_late_submission: values[18],
            shuffle_questions: values[19],
            shuffle_options: values[20],
            result_visibility: values[21],
            show_correct_answers_after_close: values[22],
            allow_resubmission: values[23],
            allow_multiple_files: values[24],
            total_points: 0,
            published_at: null,
            published_version_id: null,
            updated_at: values[25],
          });
        } else if (upper.startsWith('DELETE FROM HOMEWORK_QUESTIONS')) {
          const hwId = String(values[0]);
          this.homeworkQuestions = this.homeworkQuestions.filter(q => q.homework_id !== hwId);
        } else if (upper.startsWith('DELETE FROM HOMEWORKS')) {
          const hwId = String(values[0]);
          this.homeworks = this.homeworks.filter(h => h.id !== hwId);
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTIONS')) {
          this.homeworkQuestions.push({
            id: values[0],
            homework_id: values[1],
            version_id: values[2],
            sort_order: values[3],
            question_type: values[4],
            prompt_text: values[5],
            prompt_media_url: values[6],
            hint_text: values[7],
            points: values[8],
            is_required: values[9],
            config_json: values[10],
            created_at: values[11],
            updated_at: values[12],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_OPTIONS')) {
          this.homeworkQuestionOptions.push({
            id: values[0],
            question_id: values[1],
            option_key: values[2],
            option_text: values[3],
            right_id: values[4],
            right_text: values[5],
            sort_order: values[6],
            media_url: values[7],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_KEYS')) {
          this.homeworkQuestionKeys.push({
            id: values[0],
            question_id: values[1],
            answer_mode: values[2],
            key_json: values[3],
            rubric_points_json: values[4],
            accepted_alternates_json: values[5],
            explanation_text: values[6],
            updated_at: values[7],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_VERSIONS')) {
          this.homeworkVersions.push({
            id: values[0],
            homework_id: values[1],
            version_number: values[2],
            title: values[3],
            details: values[4],
            kind: values[5],
            due_date: values[6],
            due_at: values[7],
            duration_minutes: values[8],
            max_attempts: values[9],
            allow_retry: values[10],
            allow_late_submission: values[11],
            shuffle_questions: values[12],
            shuffle_options: values[13],
            result_visibility: values[14],
            show_correct_answers_after_close: values[15],
            allow_resubmission: values[16],
            allow_multiple_files: values[17],
            total_points: values[18],
            snapshot_json: values[19],
            version_status: upper.includes("'DRAFT'") ? 'DRAFT' : 'PUBLISHED',
          });
        } else if (upper.startsWith("UPDATE HOMEWORK_VERSIONS SET VERSION_STATUS = 'SUPERSEDED'")) {
          const hwId = String(values[1]);
          const keepId = String(values[2]);
          for (const v of this.homeworkVersions) {
            if (v.homework_id === hwId && v.id !== keepId && v.version_status === 'PUBLISHED') {
              v.version_status = 'SUPERSEDED';
            }
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET TITLE = ?') && upper.includes("STATUS = 'PUBLISHED'")) {
          const id = String(values[22]);
          const hw = this.homeworks.find(h => h.id === id);
          if (hw) {
            hw.title = values[0];
            hw.details = values[1];
            hw.kind = values[2];
            hw.due_date = values[3];
            hw.due_at = values[4];
            hw.available_from = values[5];
            hw.duration_minutes = values[6];
            hw.max_attempts = values[7];
            hw.allow_retry = values[8];
            hw.allow_late_submission = values[9];
            hw.shuffle_questions = values[10];
            hw.shuffle_options = values[11];
            hw.result_visibility = values[12];
            hw.show_correct_answers_after_close = values[13];
            hw.allow_resubmission = values[14];
            hw.allow_multiple_files = values[15];
            hw.media_urls = values[16];
            hw.grading_policy_id = values[17];
            hw.status = 'PUBLISHED';
            hw.is_official = 1;
            hw.total_points = values[18];
            hw.published_at = hw.published_at ?? values[19];
            hw.published_version_id = values[20];
            hw.draft_version_id = null;
            hw.updated_at = values[21];
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET STATUS =')) {
          const [totalPts, pubAt, verId, updAt, id] = values;
          const hw = this.homeworks.find(h => h.id === id);
          if (hw) {
            hw.status = 'PUBLISHED';
            hw.is_official = 1;
            hw.total_points = totalPts;
            hw.published_at = hw.published_at ?? pubAt;
            hw.published_version_id = verId;
            hw.updated_at = updAt;
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET TOTAL_POINTS =')) {
          const hw = this.homeworks.find(h => h.id === String(values[2]));
          if (hw) hw.total_points = values[0];
        } else if (upper.startsWith('INSERT OR IGNORE INTO USER_NOTIFICATIONS')) {
          this.notifications.push({ id: values[0], user_id: values[1], type: values[2], related_id: values[5], dedupe_key: values[8] });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_ATTEMPTS')) {
          this.homeworkAttempts.push({
            id: values[0],
            homework_id: values[1],
            version_id: values[2],
            student_id: values[3],
            group_id: values[4],
            attempt_number: values[5],
            status: 'IN_PROGRESS',
            question_order_json: values[6],
            option_orders_json: values[7],
            started_at: values[8],
            expires_at: values[9],
            max_score: values[10],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_STUDENT_PROGRESS')) {
          const hwId = String(values[0]);
          const stuId = String(values[1]);
          const existing = this.homeworkProgress.find(p => p.homework_id === hwId && p.student_id === stuId);
          if (!existing) {
            this.homeworkProgress.push({
              homework_id: hwId,
              student_id: stuId,
              group_id: values[2],
              status: upper.includes("'IN_PROGRESS'") ? 'IN_PROGRESS' : 'OPENED',
              opened_at: values[3],
            });
          }
        }
        return { success: true, meta: { changes: 1 } };
      },
    };
    return stmt;
  }

  async batch(stmts: any[]) {
    const out = [];
    for (const s of stmts) out.push(await s.run());
    return out;
  }
}

const teacherUser: UserContext = {
  userId: 't_math_eng',
  phoneNumber: '7710001',
  fullName: 'أ. خالد',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};
const otherTeacherUser: UserContext = {
  userId: 't_other',
  phoneNumber: '7710002',
  fullName: 'أ. سليم',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};
const disabledTeacherUser: UserContext = {
  userId: 't_disabled',
  phoneNumber: '7710003',
  fullName: 'أ. معطل',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};
const modUser: UserContext = {
  userId: 'mod_1',
  phoneNumber: '7710004',
  fullName: 'مشرف الشعبة',
  gradeId: 10,
  sectionId: 'A',
  role: 'MODERATOR',
};
const studentUser: UserContext = {
  userId: 'stu_1',
  phoneNumber: '7710005',
  fullName: 'طالب مجتهد',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
};
const adminUser: UserContext = {
  userId: 'admin_1',
  phoneNumber: '7710006',
  fullName: 'مدير النظام',
  gradeId: 10,
  sectionId: 'A',
  role: 'ADMIN',
};

describe('Homework v2 RBAC, Subject Type Rules & Zero Key Leakage', () => {
  it('makes a repeated publish request idempotent', async () => {
    const db = new RbacTypesDb();
    db.homeworks.push({ id: 'hw_already_published', group_id: 'class_10_A', subject_id: 'sub_math', homework_mode: 'V2', status: 'PUBLISHED', published_version_id: 'hwv_existing', kind: 'NOTEBOOK', title: 'واجب منشور', due_date: '2026-12-10' });
    const response = await handlePublishHomeworkV2('hw_already_published', teacherUser, { DB: db as any } as Env);
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.duplicate).toBe(true);
    expect(db.homeworkVersions).toHaveLength(0);
    expect(db.notifications).toHaveLength(0);
  });

  it('restricts student-only homework endpoints to live STUDENT accounts', async () => {
    const db = new RbacTypesDb();
    expect(await verifyActiveStudentMember(studentUser, 'class_10_A', db as any)).toBeNull();
    for (const nonStudent of [teacherUser, otherTeacherUser, modUser, adminUser]) {
      const denied = await verifyActiveStudentMember(nonStudent, 'class_10_A', db as any);
      expect(denied?.status).toBe(403);
      expect(await denied?.text()).toContain('FORBIDDEN_STUDENT_ONLY');
    }
  });

  it('enforces subject-restricted question types strictly', () => {
    expect(isQuestionTypeAllowedForSubject('MCQ', 'sub_math')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('TRUE_FALSE', 'sub_math')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('TRANSLATION', 'sub_english')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('TRANSLATION', 'sub_math')).toBe(false);
    expect(isQuestionTypeAllowedForSubject('HISTORY_DATE', 'sub_history')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('HISTORY_DATE', 'sub_geography')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('HISTORY_DATE', 'sub_english')).toBe(false);
    expect(isQuestionTypeAllowedForSubject('QURAN_MEANING', 'sub_quran')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('QURAN_MEANING', 'sub_islamic')).toBe(false);
    expect(isQuestionTypeAllowedForSubject('HADITH_MEANING', 'sub_islamic')).toBe(true);
    expect(isQuestionTypeAllowedForSubject('HADITH_MEANING', 'sub_quran')).toBe(false);

    expect(getAllowedQuestionTypesForSubject('sub_math')).not.toContain('TRANSLATION');
    expect(getAllowedQuestionTypesForSubject('sub_english')).toContain('TRANSLATION');
  });

  it('allows assigned active teachers and rejects students, moderators, disabled users, unassigned subjects, and non-members', async () => {
    const db = new RbacTypesDb();
    const env = { DB: db as any } as Env;

    const assignRes = await handleGetTeacherAssignments(teacherUser, env);
    expect(assignRes.status).toBe(200);
    const assignJson = (await assignRes.json()) as any;
    expect(assignJson.assignments).toHaveLength(2); // class_10_B excluded because membership is REMOVED!

    expect((await handleGetTeacherAssignments(studentUser, env)).status).toBe(403);
    expect((await handleGetTeacherAssignments(modUser, env)).status).toBe(403);

    expect((await authorizeTeacherForSubject(teacherUser, 'class_10_A', 'sub_math', db as any)).authorized).toBe(true);
    expect((await authorizeTeacherForSubject(teacherUser, 'class_10_A', 'sub_quran', db as any)).authorized).toBe(false);
    expect((await authorizeTeacherForSubject(otherTeacherUser, 'class_10_A', 'sub_math', db as any)).authorized).toBe(false);
    expect((await authorizeTeacherForSubject(teacherUser, 'class_10_B', 'sub_math', db as any)).authorized).toBe(false);
    expect((await authorizeTeacherForSubject(disabledTeacherUser, 'class_10_A', 'sub_math', db as any)).authorized).toBe(false);
    expect((await authorizeTeacherForSubject(modUser, 'class_10_A', 'sub_math', db as any, { allowAdminOverride: true })).authorized).toBe(false);
    expect((await authorizeTeacherForSubject(studentUser, 'class_10_A', 'sub_math', db as any, { allowAdminOverride: true })).authorized).toBe(false);

    // Admin override succeeds only when explicitly allowed AND logs to audit log
    const adminAuth = await authorizeTeacherForSubject(adminUser, 'class_10_A', 'sub_math', db as any, {
      allowAdminOverride: true,
      auditAction: 'ADMIN_OVERRIDE_TEST',
      targetId: 'hw_1',
    });
    expect(adminAuth.authorized).toBe(true);
    expect(adminAuth.isAdminOverride).toBe(true);
    expect(db.auditLogs).toHaveLength(1);
  });

  it('blocks disallowed question type on homework creation (TRANSLATION in math) and forbids students/moderators from creating', async () => {
    const db = new RbacTypesDb();
    const env = { DB: db as any } as Env;

    const studentCreate = await handleCreateHomeworkV2(
      studentUser,
      new Request('https://example.test/api/v1/teacher/homeworks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'تخريب',
          dueDate: '2026-12-30',
          kind: 'INTERACTIVE',
        }),
      }),
      env
    );
    expect(studentCreate.status).toBe(403);

    const modCreate = await handleCreateHomeworkV2(
      modUser,
      new Request('https://example.test/api/v1/teacher/homeworks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'واجب مشرف',
          dueDate: '2026-12-30',
          kind: 'NOTEBOOK',
        }),
      }),
      env
    );
    expect(modCreate.status).toBe(403);

    const wrongSubjectType = await handleCreateHomeworkV2(
      teacherUser,
      new Request('https://example.test/api/v1/teacher/homeworks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'سؤال ترجمة في الرياضيات',
          dueDate: '2026-12-30',
          kind: 'INTERACTIVE',
          status: 'PUBLISHED',
          questions: [
            {
              questionType: 'TRANSLATION',
              promptText: 'Translate Knowledge is light',
              points: 5,
              answerKey: { key: { correctAnswer: 'العلم نور' } },
            },
          ],
        }),
      }),
      env
    );
    expect(wrongSubjectType.status).toBe(422);
    expect(db.homeworks).toHaveLength(0);
  });

  it('never leaks answer keys or option sort orders in student endpoints while teacher detail receives full keys', async () => {
    const db = new RbacTypesDb();
    const env = { DB: db as any } as Env;

    const createRes = await handleCreateHomeworkV2(
      teacherUser,
      new Request('https://example.test/api/v1/teacher/homeworks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_english',
          title: 'اختبار المفردات والتوصيل',
          dueDate: '2026-12-30',
          kind: 'INTERACTIVE',
          status: 'PUBLISHED',
          shuffleQuestions: true,
          shuffleOptions: true,
          questions: [
            {
              questionType: 'MCQ',
              promptText: 'What is the opposite of hot?',
              points: 2,
              options: [
                { optionText: 'Cold', isCorrect: true },
                { optionText: 'Warm', isCorrect: false },
                { optionText: 'Dry', isCorrect: false },
              ],
            },
            {
              questionType: 'MATCHING',
              promptText: 'Match the pairs',
              points: 4,
              options: [
                { optionText: 'Sun', rightText: 'الشمس' },
                { optionText: 'Moon', rightText: 'القمر' },
              ],
            },
            {
              questionType: 'ORDERING',
              promptText: 'Order alphabetically',
              points: 3,
              options: [
                { optionText: 'Apple', sortOrder: 1 },
                { optionText: 'Banana', sortOrder: 2 },
                { optionText: 'Cherry', sortOrder: 3 },
              ],
            },
            {
              questionType: 'TRANSLATION',
              promptText: 'Translate: Time is gold',
              points: 5,
              answerKey: { key: { correctAnswer: 'الوقت كالذهب' }, explanationText: 'تعبير مشهور' },
            },
          ],
        }),
      }),
      env
    );
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as any;
    const hwId = created.homeworkId as string;

    // Student list dynamically includes ONLY sub_english (the only subject with a published homework)
    const listRes = await handleGetStudentHomeworksV2(
      studentUser,
      new Request('https://example.test/api/v1/homeworks/v2?groupId=class_10_A'),
      env
    );
    expect(listRes.status).toBe(200);
    const listData = (await listRes.json()) as any;
    expect(listData.availableSubjects.map((s: any) => s.subjectId)).toEqual(['sub_english']);

    // Student detail must NOT contain answer keys or secret text
    const detailRes = await handleGetStudentHomeworkDetailV2(hwId, studentUser, env);
    expect(detailRes.status).toBe(200);
    const detailRaw = await detailRes.text();
    expect(detailRaw).not.toContain('الوقت كالذهب');
    expect(detailRaw).not.toContain('correctOptionIds');
    expect(detailRaw).not.toContain('explanationText');

    // Start attempt -> check sanitized student payload
    const startRes = await handleStartOrResumeAttemptV2(hwId, studentUser, env);
    expect(startRes.status).toBe(201);
    const startRaw = await startRes.text();
    expect(startRaw).not.toContain('isCorrect');
    expect(startRaw).not.toContain('correctOption');
    expect(startRaw).not.toContain('correctAnswer');
    expect(startRaw).not.toContain('correctOrderIds');
    expect(startRaw).not.toContain('sortOrder');
    expect(startRaw).not.toContain('الوقت كالذهب');

    const startJson = JSON.parse(startRaw);
    const matchingQ = startJson.questions.find((q: any) => q.questionType === 'MATCHING');
    expect(matchingQ.leftItems).toHaveLength(2);
    expect(JSON.stringify(matchingQ.leftItems)).not.toContain('rightId');
    expect(JSON.stringify(matchingQ.leftItems)).not.toContain('rightText');
    expect(matchingQ.rightItems).toHaveLength(2);
    expect(matchingQ.rightItems[0].rightId).toMatch(/^hwr_/);

    // Teacher detail DOES contain answerKey (authorized for sub_english)
    const teacherDetailRes = await handleGetTeacherHomeworkDetail(hwId, teacherUser, env);
    expect(teacherDetailRes.status).toBe(200);
    const teacherDetail = (await teacherDetailRes.json()) as any;
    expect(teacherDetail.questions.some((q: any) => q.answerKey?.key?.correctAnswer === 'الوقت كالذهب')).toBe(true);

    // Other teacher NOT assigned to sub_english gets 403 on teacher detail
    const unauthTeacherRes = await handleGetTeacherHomeworkDetail(hwId, otherTeacherUser, env);
    expect(unauthTeacherRes.status).toBe(403);
  });
});
