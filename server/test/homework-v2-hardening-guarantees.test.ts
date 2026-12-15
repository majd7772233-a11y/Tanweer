import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import { gradeQuestionAnswer } from '../src/services/homeworkGrading';
import {
  clearPushTokenCacheForTests,
  isPushProvisioned,
  resolveAndroidChannelForEvent,
  retryPendingPushDeliveries,
  sendPushToUsers,
} from '../src/services/push';
import { handleUpdatePushToken } from '../src/services/devices';
import {
  handleCreateAdminTeacherAssignment,
  handleDeleteAdminTeacherAssignment,
  handleGetTeacherAssignmentsAuditReport,
  handleGetAdminTeacherAssignmentsMeta,
  handleListAdminTeacherAssignments,
} from '../src/services/teacherAssignments';
import { authorizeTeacherForSubject } from '../src/services/homeworkAuth';
import {
  handleOpenLessonPage,
  handleRecordLessonPageView,
  handleRecordStudentContentProgress,
  issueMediaPageReceiptIfApplicable,
} from '../src/services/lessonProgress';
import {
  handleGetGradingPolicies,
  handleGetTeacherHomeworkAnalytics,
  handleGetTeacherReportsOverview,
  handleUpsertGradingPolicy,
} from '../src/services/homeworkAnalytics';
import {
  handleCreateHomeworkV2,
  handleReviewStudentSubmission,
} from '../src/services/homeworkV2Teacher';
import {
  handleStartOrResumeAttemptV2,
  handleSubmitAttemptV2,
  handleSubmitHandwrittenNotebookV2,
} from '../src/services/homeworkV2Student';

// Helper generating a real PKCS8 RSA keypair via WebCrypto for authentic RS256 JWT signing tests
async function createTestServiceAccountJson(): Promise<string> {
  const keyPair = (await crypto.subtle.generateKey(
    {
      name: 'RSASSA-PKCS1-v1_5',
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: 'SHA-256',
    },
    true,
    ['sign', 'verify']
  )) as CryptoKeyPair;
  const pkcs8 = (await crypto.subtle.exportKey('pkcs8', keyPair.privateKey)) as ArrayBuffer;
  const b64 = btoa(String.fromCharCode(...new Uint8Array(pkcs8)));
  const lines = b64.match(/.{1,64}/g)?.join('\n') || b64;
  const privateKey = `-----BEGIN PRIVATE KEY-----\n${lines}\n-----END PRIVATE KEY-----`;
  return JSON.stringify({
    client_email: 'tanweer-push-test@tanweer-demo.iam.gserviceaccount.com',
    private_key: privateKey,
    token_uri: 'https://oauth2.googleapis.com/token',
  });
}

class HardeningTestDb {
  users: Record<string, { id: string; role: string; status: string; full_name: string; phone_number: string }> = {
    admin_1: { id: 'admin_1', role: 'ADMIN', status: 'ACTIVE', full_name: 'أ. المدير', phone_number: '7700001' },
    teacher_1: { id: 'teacher_1', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. خالد', phone_number: '7700002' },
    teacher_2: { id: 'teacher_2', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. طارق', phone_number: '7700003' },
    mod_1: { id: 'mod_1', role: 'MODERATOR', status: 'ACTIVE', full_name: 'مشرف الشعبة', phone_number: '7700004' },
    stu_1: { id: 'stu_1', role: 'STUDENT', status: 'ACTIVE', full_name: 'سعيد محمد', phone_number: '7700005' },
    stu_2: { id: 'stu_2', role: 'STUDENT', status: 'ACTIVE', full_name: 'عمر علي', phone_number: '7700006' },
  };
  groups: Record<string, { id: string; name: string; type: string }> = {
    g_10a: { id: 'g_10a', name: 'العاشر أ', type: 'CLASS' },
    g_10b: { id: 'g_10b', name: 'العاشر ب', type: 'CLASS' },
  };
  subjects: Record<string, { id: string; name_ar: string; icon: string; color_hex: string }> = {
    sub_math: { id: 'sub_math', name_ar: 'الرياضيات', icon: '📐', color_hex: '#00E5FF' },
    sub_english: { id: 'sub_english', name_ar: 'اللغة الإنجليزية', icon: '🇬🇧', color_hex: '#FF9100' },
  };
  groupMembers: Array<{ id?: string; group_id: string; user_id: string; role: string; status: string }> = [
    { group_id: 'g_10a', user_id: 'teacher_1', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_1', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_2', role: 'STUDENT', status: 'ACTIVE' },
  ];
  teacherAssignments: Array<{ id: string; teacher_id: string; group_id: string; subject_id: string; assigned_by?: string; created_at?: number }> = [
    { id: 'ta_init', teacher_id: 'teacher_1', group_id: 'g_10a', subject_id: 'sub_math', assigned_by: 'admin_1', created_at: 1000 },
  ];
  teacherAssignmentAuditLog: any[] = [];
  gradingPolicies: any[] = [];
  homeworks: any[] = [];
  homeworkVersions: any[] = [];
  homeworkQuestions: any[] = [];
  homeworkOptions: any[] = [];
  homeworkKeys: any[] = [];
  homeworkAttempts: any[] = [];
  homeworkAnswers: any[] = [];
  homeworkProgress: any[] = [];
  homeworkReviews: any[] = [];
  homeworkAnswerReviews: any[] = [];
  homeworkHandwritten: any[] = [];
  homeworkSubmissionMedia: any[] = [];
  mediaBlobs: Record<string, { id: string; uploaded_by: string; mime_type: string; file_size: number; checksum: string }> = {
    med_1: { id: 'med_1', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 20480, checksum: 'hash_same' },
    med_2: { id: 'med_2', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 20480, checksum: 'hash_same' },
    med_3: { id: 'med_3', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 31000, checksum: 'hash_unique_3' },
  };
  contents: any[] = [
    { id: 'cnt_pages', group_id: 'g_10a', status: 'PUBLISHED', views_count: 0 },
    { id: 'cnt_zero_pages', group_id: 'g_10a', status: 'PUBLISHED', views_count: 0 },
    { id: 'cnt_other_group', group_id: 'g_10b', status: 'PUBLISHED', views_count: 0 },
  ];
  contentMedia: any[] = [
    { id: 'pg_1', content_id: 'cnt_pages', object_key: 'lesson/pg1.jpg' },
    { id: 'pg_2', content_id: 'cnt_pages', object_key: 'lesson/pg2.jpg' },
  ];
  studentContentPageViews: any[] = [];
  studentContentProgress: any[] = [];
  lessonPageViewReceipts: any[] = [];
  notifications: any[] = [];
  devices: Array<{ device_id: string; user_id: string; push_token: string | null; last_seen: number }> = [
    { device_id: 'dev_stu1_a', user_id: 'stu_1', push_token: 'fcm_tok_stu1_valid', last_seen: 100 },
    { device_id: 'dev_stu1_b', user_id: 'stu_1', push_token: 'fcm_tok_stu1_dead', last_seen: 100 },
    { device_id: 'dev_stu2_a', user_id: 'stu_2', push_token: 'fcm_tok_stu2_retry', last_seen: 100 },
    // Different group user should NOT receive g_10a push!
    { device_id: 'dev_other', user_id: 'teacher_2', push_token: 'fcm_tok_other_group', last_seen: 100 },
  ];
  pushDeliveryLog: any[] = [];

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
          return (u ? { ...u } : null) as T | null;
        }
        if (upper.includes('FROM GROUPS WHERE ID = ?')) {
          return (this.groups[String(values[0])] || null) as T | null;
        }
        if (upper.includes('FROM SUBJECTS WHERE')) {
          const target = String(values[0]).toLowerCase();
          const sub = Object.values(this.subjects).find(s => s.id.toLowerCase() === target);
          return (sub || null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE GROUP_ID = ? AND USER_ID = ?')) {
          const [gid, uid] = values.map(String);
          const m = this.groupMembers.find(x => x.group_id === gid && x.user_id === uid && (!upper.includes("STATUS = 'ACTIVE'") || x.status === 'ACTIVE'));
          return (m ? { ...m } : null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE USER_ID = ? AND GROUP_ID = ?')) {
          const [uid, gid] = values.map(String);
          const m = this.groupMembers.find(x => x.group_id === gid && x.user_id === uid && (!upper.includes("STATUS = 'ACTIVE'") || x.status === 'ACTIVE'));
          return (m ? { ok: 1, ...m } : null) as T | null;
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS WHERE ID = ?')) {
          return (this.teacherAssignments.find(a => a.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS WHERE TEACHER_ID = ? AND GROUP_ID = ? AND LOWER(SUBJECT_ID) = ?')) {
          const [tid, gid, sub] = values.map(String);
          return (this.teacherAssignments.find(a => a.teacher_id === tid && a.group_id === gid && a.subject_id.toLowerCase() === sub.toLowerCase()) || null) as T | null;
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS WHERE TEACHER_ID = ? AND GROUP_ID = ?')) {
          const [tid, gid, sub, canon] = values.map(String);
          const found = this.teacherAssignments.find(
            a => a.teacher_id === tid && a.group_id === gid && (a.subject_id === sub || a.subject_id.replace(/^sub_/, '').toLowerCase() === canon)
          );
          return (found ? { id: found.id } : null) as T | null;
        }
        if (upper.includes('SELECT 1 AS OK FROM TEACHER_ASSIGNMENTS')) {
          const [tid, gid] = values.map(String);
          const found = this.teacherAssignments.find(a => a.teacher_id === tid && a.group_id === gid);
          return (found ? { ok: 1 } : null) as T | null;
        }
        if (upper.includes('FROM GRADING_POLICIES') && upper.includes('WHERE IS_ACTIVE = 1')) {
          const gid = String(values[0] || '');
          const match =
            this.gradingPolicies.find(p => p.is_active === 1 && p.group_id === gid) ||
            this.gradingPolicies.find(p => p.is_active === 1 && !p.group_id);
          return (match || null) as T | null;
        }
        if (upper.includes('SELECT ID FROM GRADING_POLICIES WHERE ID = ?')) {
          return (this.gradingPolicies.find(p => p.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM CONTENTS WHERE ID = ?')) {
          return (this.contents.find(c => c.id === String(values[0])) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          return { cnt: this.contentMedia.filter(m => m.content_id === String(values[0])).length } as T;
        }
        if (upper.startsWith('SELECT ID FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const [cid, p1, p2] = values.map(String);
          const found = this.contentMedia.find(m => m.content_id === cid && (m.id === p1 || m.object_key === p2));
          return (found ? { id: found.id } : null) as T | null;
        }
        if (upper.startsWith('SELECT FIRST_VIEWED_AT, LAST_VERIFIED_PAGE_ID')) {
          return (this.studentContentProgress.find(p => p.content_id === String(values[0]) && p.student_id === String(values[1])) || null) as T | null;
        }
        if (upper.includes('FROM MEDIA_BLOBS WHERE ID = ?')) {
          return (this.mediaBlobs[String(values[0])] || null) as T | null;
        }
        if (upper.startsWith('SELECT ID FROM HOMEWORKS WHERE ID = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[0]));
          return (hw ? { id: hw.id } : null) as T | null;
        }
        if (upper.includes('FROM HOMEWORKS') && (upper.includes('WHERE ID = ?') || upper.includes('WHERE H.ID = ?'))) {
          return (this.homeworks.find(h => h.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ?')) {
          return (this.homeworkVersions.find(v => v.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND STATUS =')) {
          return (this.homeworkAttempts.find(a => a.homework_id === String(values[0]) && a.student_id === String(values[1]) && a.status === 'IN_PROGRESS') || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE ID = ? AND HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          return (this.homeworkAttempts.find(a => a.id === String(values[0]) && a.homework_id === String(values[1]) && a.student_id === String(values[2])) || null) as T | null;
        }
        if (upper.startsWith('SELECT ID, QUESTION_TYPE, POINTS FROM HOMEWORK_QUESTIONS WHERE ID = ?')) {
          return (this.homeworkQuestions.find(q => q.id === String(values[0])) || null) as T | null;
        }
        if (upper.startsWith('SELECT ANSWER_MODE, KEY_JSON, RUBRIC_POINTS_JSON, ACCEPTED_ALTERNATES_JSON FROM HOMEWORK_QUESTION_KEYS')) {
          return (this.homeworkKeys.find(k => k.question_id === String(values[0])) || null) as T | null;
        }
        if (upper.startsWith('SELECT ID, AWARDED_SCORE, MAX_SCORE FROM HOMEWORK_ANSWERS')) {
          return (this.homeworkAnswers.find(a => a.id === String(values[0]) && a.attempt_id === String(values[1])) || null) as T | null;
        }
        if (upper.startsWith('SELECT SUM(COALESCE(AWARDED_SCORE, 0)) AS TOTAL_AWARDED FROM HOMEWORK_ANSWERS')) {
          const ans = this.homeworkAnswers.filter(a => a.attempt_id === String(values[0]));
          return { total_awarded: ans.reduce((s, a) => s + Number(a.awarded_score || 0), 0) } as T;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM HOMEWORK_SUBMISSION_MEDIA')) {
          return { cnt: this.homeworkSubmissionMedia.filter(m => m.submission_id === String(values[0])).length } as T;
        }
        if (upper.startsWith('SELECT COUNT(*) AS TOTAL FROM CONTENTS')) {
          return { total: this.contents.filter(c => c.group_id === String(values[0]) && c.status === 'PUBLISHED').length } as T;
        }
        if (upper.includes('FROM LESSON_PAGE_VIEW_RECEIPTS WHERE RECEIPT_ID = ?')) {
          const [rid, cid, pid, sid] = values.map(String);
          return (this.lessonPageViewReceipts.find(
            r => r.receipt_id === rid && r.content_id === cid && r.page_id === pid && r.student_id === sid
          ) || null) as T | null;
        }
        return null;
      },
      all: async <T = any>(): Promise<{ results: T[] }> => {
        if (upper.includes('FROM USERS') && upper.includes("UPPER(ROLE) IN ('TEACHER', 'VERIFIED_TEACHER')")) {
          return {
            results: Object.values(this.users).filter(u => u.status === 'ACTIVE' && ['TEACHER', 'VERIFIED_TEACHER'].includes(u.role)) as T[],
          };
        }
        if (upper.includes('FROM GROUPS ORDER BY NAME')) {
          return { results: Object.values(this.groups) as T[] };
        }
        if (upper.includes('FROM SUBJECTS ORDER BY NAME_AR')) {
          return { results: Object.values(this.subjects) as T[] };
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS TA') && upper.includes('JOIN USERS U ON U.ID = TA.TEACHER_ID')) {
          const rows = this.teacherAssignments.map(a => {
            const u = this.users[a.teacher_id];
            const g = this.groups[a.group_id];
            const s = this.subjects[a.subject_id];
            const activeMem = this.groupMembers.some(m => m.group_id === a.group_id && m.user_id === a.teacher_id && m.status === 'ACTIVE');
            return {
              ...a,
              teacher_name: u?.full_name || a.teacher_id,
              teacher_phone: u?.phone_number || '',
              teacher_status: u?.status || 'ACTIVE',
              teacher_role: u?.role || 'TEACHER',
              group_name: g?.name || a.group_id,
              subject_name: s?.name_ar || a.subject_id,
              subject_icon: s?.icon || '📚',
              color_hex: s?.color_hex || '#00E5FF',
              has_active_membership: activeMem ? 1 : 0,
            };
          });
          return { results: rows as T[] };
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS TA')) {
          const tid = String(values[0]);
          return {
            results: this.teacherAssignments
              .filter(a => a.teacher_id === tid)
              .filter(a => this.groupMembers.some(m => m.group_id === a.group_id && m.user_id === tid && m.status === 'ACTIVE'))
              .map(a => ({
                group_id: a.group_id,
                group_name: this.groups[a.group_id]?.name || a.group_id,
                subject_id: a.subject_id,
                subject_name: this.subjects[a.subject_id]?.name_ar || a.subject_id,
                subject_icon: this.subjects[a.subject_id]?.icon || '📐',
                color_hex: this.subjects[a.subject_id]?.color_hex || '#00E5FF',
              })) as T[],
          };
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENT_AUDIT_LOG')) {
          return { results: this.teacherAssignmentAuditLog as T[] };
        }
        if (upper.includes('FROM GRADING_POLICIES ORDER BY')) {
          return { results: [...this.gradingPolicies].reverse() as T[] };
        }
        if (upper.includes('FROM DEVICES D') && upper.includes('JOIN GROUP_MEMBERS GM')) {
          const gid = String(values[0]);
          const targetUsers = new Set(values.slice(1).map(String));
          const rows = this.devices.filter(d =>
            targetUsers.has(d.user_id) &&
            d.push_token &&
            d.push_token.trim() !== '' &&
            this.groupMembers.some(gm => gm.group_id === gid && gm.user_id === d.user_id && gm.status === 'ACTIVE') &&
            (this.users[d.user_id]?.status ?? 'ACTIVE') === 'ACTIVE'
          );
          return { results: rows as T[] };
        }
        if (upper.includes('FROM PUSH_DELIVERY_LOG P')) {
          const now = Number(values[0]);
          const rows = this.pushDeliveryLog
            .filter(p => p.status === 'RETRY_SCHEDULED' && Number(p.attempts || 1) < 5 && (!p.next_retry_at || p.next_retry_at <= now))
            .map(p => {
              const notif = this.notifications.find(n => n.id === p.notification_id) || {};
              const dev = this.devices.find(d => d.device_id === p.device_id && d.user_id === p.user_id);
              if (!dev?.push_token) return null;
              return {
                ...p,
                title: notif.title || 'تنوير',
                body: notif.body || '',
                homework_id: notif.related_id || '',
                group_id: notif.group_id || '',
                push_token: dev.push_token,
              };
            })
            .filter(Boolean);
          return { results: rows as T[] };
        }
        if (upper.includes('FROM CONTENT_MEDIA CM') && upper.includes('JOIN CONTENTS C')) {
          const needle = String(values[0]);
          const rows = this.contentMedia
            .filter(m => m.id === needle || m.object_key === needle || (m.url && m.url.includes(needle)))
            .map(m => {
              const c = this.contents.find(x => x.id === m.content_id);
              return {
                page_id: m.id,
                content_id: m.content_id,
                object_key: m.object_key ?? null,
                url: m.url ?? null,
                group_id: c?.group_id || 'g_10a',
                status: c?.status || 'PUBLISHED',
              };
            });
          return { results: rows as T[] };
        }
        if (upper.includes('FROM STUDENT_CONTENT_PAGE_VIEWS SPV JOIN CONTENT_MEDIA CM')) {
          const [cid, sid] = values.map(String);
          const valid = new Set(this.contentMedia.filter(m => m.content_id === cid).map(m => m.id));
          return {
            results: this.studentContentPageViews
              .filter(v =>
                v.content_id === cid &&
                v.student_id === sid &&
                valid.has(v.page_id) &&
                (!upper.includes('PROOF_VERSION') || (Number(v.proof_version ?? 0) >= 2 && Boolean(v.receipt_id)))
              )
              .map(v => ({ page_id: v.page_id })) as T[],
          };
        }
        if (upper.includes('FROM GROUP_MEMBERS GM JOIN USERS U ON U.ID = GM.USER_ID')) {
          const gid = String(values[0]);
          return {
            results: this.groupMembers
              .filter(m => m.group_id === gid && m.status === 'ACTIVE' && this.users[m.user_id]?.role === 'STUDENT')
              .map(m => ({ user_id: m.user_id, id: m.user_id, full_name: this.users[m.user_id].full_name })) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORKS') && upper.includes("STATUS IN ('PUBLISHED', 'CLOSED')")) {
          return {
            results: this.homeworks.filter(h => ['PUBLISHED', 'CLOSED'].includes(h.status)).map(h => ({ ...h, subject_name: 'الرياضيات' })) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTIONS') && upper.includes('WHERE HOMEWORK_ID = ?')) {
          const hwId = String(values[0]);
          const vId = values[1] ? String(values[1]) : null;
          return {
            results: this.homeworkQuestions.filter(q => q.homework_id === hwId && (!vId || q.version_id === vId)) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTION_OPTIONS')) {
          return { results: this.homeworkOptions.filter(o => o.question_id === String(values[0])) as T[] };
        }
        if (upper.startsWith('SELECT ATTEMPT_NUMBER, STATUS FROM HOMEWORK_ATTEMPTS')) {
          return { results: this.homeworkAttempts.filter(a => a.homework_id === String(values[0]) && a.student_id === String(values[1])) as T[] };
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ?')) {
          return { results: this.homeworkAttempts.filter(a => a.homework_id === String(values[0])) as T[] };
        }
        if (upper.includes('FROM HOMEWORK_STUDENT_PROGRESS') && upper.includes('WHERE HOMEWORK_ID IN')) {
          const set = new Set(values.map(String));
          return { results: this.homeworkProgress.filter(p => set.has(p.homework_id)) as T[] };
        }
        if (upper.includes('FROM HOMEWORK_STUDENT_PROGRESS WHERE HOMEWORK_ID = ?')) {
          return { results: this.homeworkProgress.filter(p => p.homework_id === String(values[0])) as T[] };
        }
        if (upper.startsWith('SELECT STUDENT_ID, GROUP_ID, IS_COMPLETED, PROGRESS_PERCENT FROM STUDENT_CONTENT_PROGRESS')) {
          return { results: this.studentContentProgress as T[] };
        }
        if (upper.includes('FROM HOMEWORK_ANSWERS HA JOIN HOMEWORK_ATTEMPTS')) {
          const valid = new Set(this.homeworkAttempts.filter(a => a.homework_id === String(values[0]) && a.status !== 'IN_PROGRESS').map(a => a.id));
          return { results: this.homeworkAnswers.filter(a => valid.has(a.attempt_id)) as T[] };
        }
        return { results: [] };
      },
      run: async () => {
        if (upper.startsWith('INSERT INTO TEACHER_ASSIGNMENTS')) {
          this.teacherAssignments.push({
            id: String(values[0]),
            teacher_id: String(values[1]),
            group_id: String(values[2]),
            subject_id: String(values[3]),
            assigned_by: String(values[4]),
            created_at: Number(values[5]),
          });
        } else if (upper.startsWith('DELETE FROM TEACHER_ASSIGNMENTS WHERE ID = ?')) {
          this.teacherAssignments = this.teacherAssignments.filter(a => a.id !== String(values[0]));
        } else if (upper.startsWith('INSERT INTO GROUP_MEMBERS')) {
          const gid = String(values[0]);
          const uid = String(values[1]);
          const existing = this.groupMembers.find(m => m.group_id === gid && m.user_id === uid);
          if (existing) {
            existing.status = 'ACTIVE';
            existing.role = 'VERIFIED_TEACHER';
          } else {
            this.groupMembers.push({ group_id: gid, user_id: uid, role: 'VERIFIED_TEACHER', status: 'ACTIVE' });
          }
        } else if (upper.startsWith('INSERT INTO TEACHER_ASSIGNMENT_AUDIT_LOG')) {
          this.teacherAssignmentAuditLog.push({ id: values[0], action: values[1], assignment_id: values[2] });
        } else if (upper.startsWith('UPDATE GRADING_POLICIES SET IS_ACTIVE = 0')) {
          for (const p of this.gradingPolicies) p.is_active = 0;
        } else if (upper.startsWith('INSERT INTO GRADING_POLICIES')) {
          this.gradingPolicies.push({
            id: values[0],
            group_id: values[1],
            name: values[2],
            excellent_min: values[3],
            very_good_min: values[4],
            good_min: values[5],
            pass_min: values[6],
            is_active: values[7],
            created_by: values[8],
            created_at: values[9],
            updated_at: values[10],
          });
        } else if (upper.startsWith('INSERT INTO LESSON_PAGE_VIEW_RECEIPTS')) {
          this.lessonPageViewReceipts.push({
            receipt_id: String(values[0]),
            content_id: String(values[1]),
            page_id: String(values[2]),
            student_id: String(values[3]),
            token_hash: String(values[4]),
            issued_at: Number(values[5]),
            expires_at: Number(values[6]),
            consumed_at: null,
          });
        } else if (upper.startsWith('UPDATE LESSON_PAGE_VIEW_RECEIPTS SET CONSUMED_AT = ?')) {
          const [consumedAt, rid, cid, pid, sid] = [Number(values[0]), String(values[1]), String(values[2]), String(values[3]), String(values[4])];
          const row = this.lessonPageViewReceipts.find(
            r => r.receipt_id === rid && r.content_id === cid && r.page_id === pid && r.student_id === sid && r.consumed_at == null
          );
          if (!row) return { success: true, meta: { changes: 0 } };
          row.consumed_at = consumedAt;
          return { success: true, meta: { changes: 1 } };
        } else if (upper.startsWith('INSERT INTO STUDENT_CONTENT_PAGE_VIEWS')) {
          const [cid, sid, pid] = [String(values[0]), String(values[1]), String(values[2])];
          const existing = this.studentContentPageViews.find(v => v.content_id === cid && v.student_id === sid && v.page_id === pid);
          if (existing) {
            existing.view_count = (existing.view_count || 1) + 1;
            existing.receipt_id = values[6] ?? existing.receipt_id;
            existing.proof_version = values[7] ?? existing.proof_version ?? 2;
          } else {
            this.studentContentPageViews.push({
              content_id: cid,
              student_id: sid,
              page_id: pid,
              group_id: values[3],
              first_viewed_at: values[4],
              last_viewed_at: values[5],
              receipt_id: values[6] ?? null,
              proof_version: values[7] ?? 2,
              view_count: 1,
            });
          }
        } else if (upper.startsWith('INSERT INTO STUDENT_CONTENT_PROGRESS')) {
          const [cid, sid] = [String(values[0]), String(values[1])];
          const existing = this.studentContentProgress.find(p => p.content_id === cid && p.student_id === sid);
          const row = {
            content_id: cid,
            student_id: sid,
            group_id: values[2],
            first_viewed_at: values[3],
            last_viewed_at: values[4],
            progress_percent: values[5],
            viewed_pages_count: values[6],
            total_pages_count: values[7],
            is_completed: values[8],
            completed_at: values[9],
            completion_method: values[10],
            progress_stage: values[11],
            completion_policy: values[12],
            last_verified_page_id: values[13],
          };
          if (existing) Object.assign(existing, row);
          else this.studentContentProgress.push(row);
        } else if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = ?')) {
          const lockToken = String(values[0]);
          const lockExp = Number(values[1]);
          const now = Number(values[2]);
          const hwId = String(values[3]);
          const hw = this.homeworks.find(h => h.id === hwId);
          if (!hw) return { success: true, meta: { changes: 0 } };
          if (upper.includes('AND STATUS = ?')) {
            if (hw.status !== String(values[4])) return { success: true, meta: { changes: 0 } };
          }
          if (hw.publish_lock_token && Number(hw.publish_lock_expires_at || 0) > now) {
            return { success: true, meta: { changes: 0 } };
          }
          hw.publish_lock_token = lockToken;
          hw.publish_lock_expires_at = lockExp;
          return { success: true, meta: { changes: 1 } };
        } else if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = NULL')) {
          const hwId = String(values[values.length - 2]);
          const lockToken = String(values[values.length - 1]);
          const hw = this.homeworks.find(h => h.id === hwId && h.publish_lock_token === lockToken);
          if (hw) {
            hw.publish_lock_token = null;
            hw.publish_lock_expires_at = null;
          }
        } else if (upper.startsWith('UPDATE DEVICES SET PUSH_TOKEN = NULL')) {
          for (const d of this.devices) {
            if (d.user_id === String(values[0]) && d.device_id === String(values[1]) && d.push_token === String(values[2])) {
              d.push_token = null;
            }
          }
        } else if (upper.startsWith('UPDATE DEVICES SET PUSH_TOKEN = ?')) {
          const dev = this.devices.find(d => d.user_id === String(values[2]) && d.device_id === String(values[3]));
          if (dev) dev.push_token = values[0] ? String(values[0]) : null;
        } else if (upper.startsWith('INSERT INTO PUSH_DELIVERY_LOG')) {
          const id = String(values[0]);
          const existing = this.pushDeliveryLog.find(p => p.id === id);
          const entry = {
            id,
            notification_id: values[1],
            user_id: values[2],
            device_id: values[3],
            event_type: values[4],
            status: values[5],
            provider_message_id: values[6],
            error_code: values[7],
            error_message: values[8],
            attempts: values[9],
            next_retry_at: values[10],
          };
          if (existing) Object.assign(existing, entry);
          else this.pushDeliveryLog.push(entry);
        } else if (upper.startsWith('INSERT OR IGNORE INTO USER_NOTIFICATIONS')) {
          this.notifications.push({ id: values[0], user_id: values[1], type: values[2], title: values[3], body: values[4], related_id: values[5], group_id: values[7] });
        } else if (upper.startsWith('INSERT INTO HOMEWORKS')) {
          this.homeworks.push({
            id: values[0],
            group_id: values[1],
            study_date: values[2],
            due_date: values[3],
            subject_id: values[4],
            title: values[5],
            details: values[6],
            media_urls: values[9],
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
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTIONS')) {
          this.homeworkQuestions.push({ id: values[0], homework_id: values[1], version_id: values[2], sort_order: values[3], question_type: values[4], prompt_text: values[5], points: values[8], config_json: values[10] });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_OPTIONS')) {
          this.homeworkOptions.push({ id: values[0], question_id: values[1], option_key: values[2], option_text: values[3], sort_order: values[6] });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_KEYS')) {
          this.homeworkKeys.push({ id: values[0], question_id: values[1], answer_mode: values[2], key_json: values[3], rubric_points_json: values[4], accepted_alternates_json: values[5] });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_VERSIONS')) {
          this.homeworkVersions.push({
            id: values[0],
            homework_id: values[1],
            version_number: values[2],
            title: values[3],
            total_points: values[18],
            snapshot_json: values[19],
            grading_policy_id: values[27],
            grading_policy_snapshot_json: values[28],
            version_status: 'PUBLISHED',
          });
        } else if (upper.startsWith('UPDATE HOMEWORKS SET TITLE = ?') && upper.includes("STATUS = 'PUBLISHED'")) {
          const hw = this.homeworks.find(h => h.id === String(values[22]));
          if (hw) {
            hw.status = 'PUBLISHED';
            hw.available_from = values[5];
            hw.grading_policy_id = values[17];
            hw.total_points = values[18];
            hw.published_version_id = values[20];
            hw.publish_lock_token = null;
            hw.publish_lock_expires_at = null;
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_ATTEMPTS')) {
          this.homeworkAttempts.push({
            id: values[0],
            homework_id: values[1],
            version_id: values[2],
            student_id: values[3],
            group_id: values[4],
            attempt_number: values[5],
            status: 'IN_PROGRESS',
            max_score: values[10],
          });
        } else if (upper.startsWith('UPDATE HOMEWORK_ATTEMPTS SET STATUS = ?')) {
          const att = this.homeworkAttempts.find(a => a.id === String(values[11]));
          if (att) {
            att.status = values[0];
            att.auto_score = values[3];
            att.final_score = values[4];
            att.max_score = values[5];
            att.percentage = values[6];
            att.review_status = values[7];
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_ATTEMPTS SET MANUAL_SCORE = ?')) {
          const att = this.homeworkAttempts.find(a => a.id === String(values[6]));
          if (att) {
            att.manual_score = values[0];
            att.final_score = values[1];
            att.percentage = values[2];
            att.status = 'GRADED';
            att.review_status = 'APPROVED';
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_ANSWERS')) {
          const existing = this.homeworkAnswers.find(a => a.attempt_id === String(values[1]) && a.question_id === String(values[2]));
          if (existing?.is_teacher_locked === 1) {
            // Protect teacher lock!
          } else if (values.length >= 21) {
            const row = {
              id: existing?.id || values[0],
              attempt_id: values[1],
              question_id: values[2],
              question_type: values[3],
              awarded_score: values[12],
              max_score: values[13],
              is_teacher_locked: 0,
            };
            if (existing) Object.assign(existing, row);
            else this.homeworkAnswers.push(row);
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_ANSWERS SET AWARDED_SCORE = ?')) {
          const ans = this.homeworkAnswers.find(a => a.id === String(values[6]));
          if (ans) {
            ans.awarded_score = values[0];
            ans.needs_review = 0;
            ans.is_teacher_locked = values[4] ?? 1;
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_ANSWERS SET NEEDS_REVIEW = 0')) {
          for (const ans of this.homeworkAnswers.filter(a => a.attempt_id === String(values[0]))) {
            ans.needs_review = 0;
            ans.is_teacher_locked = 1;
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_STUDENT_PROGRESS')) {
          const hwId = String(values[0]);
          const stuId = String(values[1]);
          let prog = this.homeworkProgress.find(p => p.homework_id === hwId && p.student_id === stuId);
          if (!prog) {
            prog = { homework_id: hwId, student_id: stuId, group_id: values[2], attempts_used: 0 };
            this.homeworkProgress.push(prog);
          }
          if (upper.includes("VALUES (?, ?, ?, 'GRADED'")) {
            prog.status = 'GRADED';
            prog.approved_score = values[4];
            prog.max_score = values[5];
            prog.approved_percentage = values[6];
          } else if (values.length >= 15) {
            prog.status = values[3];
            prog.approved_score = values[9];
            prog.max_score = values[10];
            prog.approved_percentage = values[11];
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

const admin: UserContext = { userId: 'admin_1', phoneNumber: '7700001', fullName: 'أ. المدير', gradeId: 10, sectionId: 'A', role: 'ADMIN' };
const teacher1: UserContext = { userId: 'teacher_1', phoneNumber: '7700002', fullName: 'أ. خالد', gradeId: 10, sectionId: 'A', role: 'TEACHER' };
const teacher2: UserContext = { userId: 'teacher_2', phoneNumber: '7700003', fullName: 'أ. طارق', gradeId: 10, sectionId: 'B', role: 'TEACHER' };
const mod1: UserContext = { userId: 'mod_1', phoneNumber: '7700004', fullName: 'مشرف الشعبة', gradeId: 10, sectionId: 'A', role: 'MODERATOR' };
const stu1: UserContext = { userId: 'stu_1', phoneNumber: '7700005', fullName: 'سعيد محمد', gradeId: 10, sectionId: 'A', role: 'STUDENT', deviceId: 'dev_stu1_a' };

describe('Homework System v2 Hardening Guarantees', () => {
  it('enforces upgraded Arabic/English grading rules, <=5 char 0.95 strict threshold, trace breakdown, and teacher override lock', async () => {
    // 1. Short word <= 5 chars should NOT auto-pass on 1-char typo ("cat" vs "car", "علم" vs "عمل")
    const shortEn = gradeQuestionAnswer(
      { id: 'q1', question_type: 'SHORT_ANSWER', points: 4, config_json: '{}' },
      [],
      { answerMode: 'SHORT_ANSWER', keyJson: JSON.stringify({ correctAnswer: 'cat', allowFuzzy: true }) },
      { text: 'car' }
    );
    expect(shortEn.awardedScore).toBe(0);
    expect(shortEn.decision).not.toBe('AUTO_CORRECT');

    // 2. English contraction expansion ("can't" == "cannot")
    const contractionRes = gradeQuestionAnswer(
      { id: 'q2', question_type: 'TRANSLATION', points: 5, config_json: '{}' },
      [],
      { answerMode: 'TRANSLATION', keyJson: JSON.stringify({ correctAnswer: 'He cannot travel today' }) },
      { text: "He can't travel today" }
    );
    expect(contractionRes.decision).toBe('AUTO_CORRECT');
    expect(contractionRes.awardedScore).toBe(5);

    // 3. Arabic hamza seat relaxation ("مسئول" == "مسؤول") & matchedAlternateText tracking
    const hamzaRes = gradeQuestionAnswer(
      { id: 'q3', question_type: 'SHORT_ANSWER', points: 4, config_json: '{}' },
      [],
      {
        answerMode: 'SHORT_ANSWER',
        keyJson: JSON.stringify({ correctAnswer: 'الإدارة السليمة' }),
        acceptedAlternatesJson: JSON.stringify(['المسؤولية المباشرة']),
      },
      { text: 'المسئولية المباشرة' }
    );
    expect(hamzaRes.awardedScore).toBe(4);
    expect(hamzaRes.matchedAlternateText).toBe('المسؤولية المباشرة');

    // 4. Concise key vs expanded valid phrasing awards keywords/rubric trace instead of blind zero
    const expandedRes = gradeQuestionAnswer(
      { id: 'q4', question_type: 'QURAN_MEANING', points: 6, config_json: '{}' },
      [],
      {
        answerMode: 'QURAN_MEANING',
        keyJson: JSON.stringify({ correctAnswer: 'الهدى والتقوى' }),
        rubricPointsJson: JSON.stringify([
          { text: 'الهدى', alternates: ['الهداية'], weight: 1 },
          { text: 'التقوى', alternates: ['الخوف من الله'], weight: 1 },
        ]),
      },
      { text: 'تعني الهداية والخوف من الله عز وجل في السر والعلن' }
    );
    expect(expandedRes.awardedScore).toBe(6);
    expect(expandedRes.achievedPoints.length).toBeGreaterThanOrEqual(2);
    expect(expandedRes.missingPoints).toHaveLength(0);

    // 5. Numeric conflict & semantic negation trace
    const conflictRes = gradeQuestionAnswer(
      { id: 'q5', question_type: 'TRANSLATION', points: 4, config_json: '{}' },
      [],
      { answerMode: 'TRANSLATION', keyJson: JSON.stringify({ correctAnswer: 'We must help others' }) },
      { text: 'We must never help others' }
    );
    expect(conflictRes.hasSemanticConflict).toBe(true);
    expect(conflictRes.awardedScore).toBe(0);

    // 6. Teacher override sets is_teacher_locked = 1 and protects grade from auto-regrade overwrite
    const db = new HardeningTestDb();
    const env = { DB: db as any } as Env;
    const hwRes = await handleCreateHomeworkV2(
      teacher1,
      new Request('https://example.test/hw', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'g_10a',
          subjectId: 'sub_math',
          title: 'اختبار القفل',
          dueDate: '2026-12-30',
          kind: 'INTERACTIVE',
          status: 'PUBLISHED',
          resultVisibility: 'IMMEDIATE',
          questions: [{ questionType: 'FILL_BLANK', promptText: 'عرّف الجبر: علم ____', points: 5, answerKey: { key: { blanks: [{ accepted: ['المعادلات'] }] } } }],
        }),
      }),
      env
    );
    expect(hwRes.status).toBe(201);
    const { homeworkId } = (await hwRes.json()) as any;
    const startRes = await handleStartOrResumeAttemptV2(homeworkId, stu1, env);
    expect(startRes.status).toBe(201);
    const startJson = (await startRes.json()) as any;
    const attemptId = startJson.attempt.id;
    const qId = startJson.questions[0].id;
    await handleSubmitAttemptV2(
      homeworkId,
      attemptId,
      stu1,
      new Request('https://example.test/sub', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ answers: [{ questionId: qId, payload: { blanks: ['مختلفة'] } }] }),
      }),
      env
    );
    const ansId = db.homeworkAnswers[0].id;
    await handleReviewStudentSubmission(
      homeworkId,
      'stu_1',
      teacher1,
      new Request('https://example.test/rev', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          action: 'OVERRIDE_GRADE',
          attemptId,
          answerOverrides: [{ answerId: ansId, awardedScore: 5, isAccepted: true, isTeacherLocked: true, note: 'ممتاز' }],
          feedback: 'ممتاز',
        }),
      }),
      env
    );
    expect(db.homeworkAnswers[0].is_teacher_locked).toBe(1);
    expect(db.homeworkAnswers[0].awarded_score).toBe(5);

    // Attempt subsequent auto-upsert at SQL layer -> lock prevents overwriting teacher's 5 points
    await db.prepare(`INSERT INTO homework_answers (id, attempt_id, question_id, question_type, awarded_score, max_score, is_teacher_locked, updated_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)`)
      .bind('hwa_new', attemptId, qId, 'FILL_BLANK', 0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 0, null, '[]', '[]', '[]', 0, Date.now()).run();
    expect(db.homeworkAnswers[0].awarded_score).toBe(5);
  });

  it('dispatches real FCM HTTP v1 pushes with WebCrypto RS256 OAuth2, cleans UNREGISTERED tokens, and retries 503', async () => {
    clearPushTokenCacheForTests();
    const db = new HardeningTestDb();
    const env = {
      DB: db as any,
      FCM_PROJECT_ID: 'tanweer-prod-project',
      FCM_SERVICE_ACCOUNT_JSON: await createTestServiceAccountJson(),
    } as Env;
    expect(isPushProvisioned(env)).toBe(true);
    expect(isPushProvisioned({ DB: db as any } as Env)).toBe(false);
    expect(resolveAndroidChannelForEvent('HOMEWORK_CLOSED')).toBe('homework_updates');
    expect(resolveAndroidChannelForEvent('HOMEWORK_REMINDER')).toBe('homework_reminders');
    expect(resolveAndroidChannelForEvent('HOMEWORK_GRADED')).toBe('homework_reviews');

    const tokenRes = await handleUpdatePushToken(
      stu1,
      new Request('https://example.test/token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pushToken: 'fcm_tok_stu1_valid' }),
      }),
      env
    );
    expect(((await tokenRes.json()) as any).remotePushProvisioned).toBe(true);

    const calls: Array<{ url: string; body: string }> = [];
    const originalFetch = globalThis.fetch;
    let stu2FailFirst = true;
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const bodyStr = String(init?.body || '');
      calls.push({ url, body: bodyStr });
      if (url.includes('oauth2.googleapis.com/token')) {
        return new Response(JSON.stringify({ access_token: 'mock_oauth_bearer_123', expires_in: 3600 }), { status: 200 });
      }
      if (url.includes('fcm.googleapis.com/v1/projects/tanweer-prod-project/messages:send')) {
        const parsed = JSON.parse(bodyStr);
        const tok = parsed.message.token;
        if (tok === 'fcm_tok_stu1_dead') {
          return new Response(JSON.stringify({ error: { status: 'NOT_FOUND', details: [{ errorCode: 'UNREGISTERED' }] } }), { status: 404 });
        }
        if (tok === 'fcm_tok_stu2_retry' && stu2FailFirst) {
          stu2FailFirst = false;
          return new Response('Service Unavailable', { status: 503 });
        }
        return new Response(JSON.stringify({ name: 'projects/tanweer-prod-project/messages/msg_ok_1' }), { status: 200 });
      }
      throw new Error(`Unexpected fetch URL: ${url}`);
    }) as typeof fetch;

    try {
      db.notifications.push(
        { id: 'n1', user_id: 'stu_1', type: 'HOMEWORK_GRADED', title: 'تم التقييم', body: 'حصلت على 10/10', related_id: 'hw_9', group_id: 'g_10a' },
        { id: 'n2', user_id: 'stu_2', type: 'HOMEWORK_GRADED', title: 'تم التقييم', body: 'حصلت على 9/10', related_id: 'hw_9', group_id: 'g_10a' }
      );
      const dispatch = await sendPushToUsers(env, {
        notificationIdsByUser: new Map([['stu_1', 'n1'], ['stu_2', 'n2']]),
        userIds: ['stu_1', 'stu_2', 'teacher_2'], // teacher_2 is NOT an active member of g_10a!
        title: 'تم التقييم',
        body: 'تفاصيل التقييم',
        eventType: 'HOMEWORK_GRADED',
        homeworkId: 'hw_9',
        groupId: 'g_10a',
      });

      expect(dispatch.provisioned).toBe(true);
      expect(dispatch.sentCount).toBe(1);
      expect(dispatch.invalidatedCount).toBe(1);
      expect(dispatch.retryScheduledCount).toBe(1);
      // Dead token automatically cleared in devices table!
      expect(db.devices.find(d => d.device_id === 'dev_stu1_b')?.push_token).toBeNull();
      // teacher_2 (different class) never pushed!
      expect(calls.some(c => c.body.includes('fcm_tok_other_group'))).toBe(false);

      // Force scheduled retry timestamp due now and retry
      for (const l of db.pushDeliveryLog) {
        if (l.status === 'RETRY_SCHEDULED') l.next_retry_at = Date.now() - 1000;
      }
      const retryRes = await retryPendingPushDeliveries(env);
      expect(retryRes.processed).toBe(1);
      expect(retryRes.sentCount).toBe(1);
    } finally {
      globalThis.fetch = originalFetch;
    }
  });

  it('manages admin teacher assignments and enforces immediate revocation', async () => {
    const db = new HardeningTestDb();
    const env = { DB: db as any } as Env;

    // Student & teacher rejected from Admin Teacher Assignment endpoints
    expect((await handleGetAdminTeacherAssignmentsMeta(stu1, env)).status).toBe(403);
    expect((await handleGetAdminTeacherAssignmentsMeta(teacher1, env)).status).toBe(403);

    // Admin creates assignment for teacher_2 on g_10b + sub_english (also activates group membership!)
    const createRes = await handleCreateAdminTeacherAssignment(
      admin,
      new Request('https://example.test/ta', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teacherId: 'teacher_2', groupId: 'g_10b', subjectId: 'sub_english' }),
      }),
      env
    );
    expect(createRes.status).toBe(201);
    const createdJson = (await createRes.json()) as any;
    const taId = createdJson.assignment.id;

    // Audit report shows unassigned subjects honestly without fabricating rows
    const auditRes = await handleGetTeacherAssignmentsAuditReport(admin, env);
    expect(auditRes.status).toBe(200);
    const auditJson = (await auditRes.json()) as any;
    expect(auditJson.auditReport).toBeTruthy();
    expect(auditJson.auditReport.unassignedTeachers).toHaveLength(0);
    expect(auditJson.auditReport.recentAuditLogs.length).toBeGreaterThanOrEqual(1);

    // Before delete: teacher_2 is authorized
    expect((await authorizeTeacherForSubject(teacher2, 'g_10b', 'sub_english', db as any)).authorized).toBe(true);

    // Delete revokes immediately!
    const delRes = await handleDeleteAdminTeacherAssignment(taId, admin, new Request('https://example.test/ta', { method: 'DELETE' }), env);
    expect(delRes.status).toBe(200);
    expect((await authorizeTeacherForSubject(teacher2, 'g_10b', 'sub_english', db as any)).authorized).toBe(false);
    expect(((await (await handleListAdminTeacherAssignments(admin, new Request('https://example.test/list'), env)).json()) as any).assignments).toHaveLength(1);
  });

  it('prevents lesson progress spoofing, handles 0-page READING_ONLY_NO_PAGES, and returns null on zero-denominator analytics', async () => {
    const db = new HardeningTestDb();
    const env = { DB: db as any, LESSON_PROGRESS_RECEIPT_SECRET: 'test-lesson-secret' } as Env;

    // 1. Spoofing blocked + nonexistent/wrong-content page rejected 404 + unverified view rejected 403
    const wrongPage = await handleRecordLessonPageView(
      'cnt_pages',
      'nonexistent_pg',
      stu1,
      new Request('https://example.test/v', { method: 'POST', body: '{}' }),
      env
    );
    expect(wrongPage.status).toBe(404);

    const unforgedReject = await handleRecordLessonPageView(
      'cnt_pages',
      'pg_1',
      stu1,
      new Request('https://example.test/v', { method: 'POST', body: '{}' }),
      env
    );
    expect(unforgedReject.status).toBe(403);
    expect(await unforgedReject.text()).toContain('UNVERIFIED_PAGE_VIEW_PROOF');

    // Deprecated /open endpoint must refuse to mint receipts directly
    const openRefused = await handleOpenLessonPage('cnt_pages', 'pg_1', stu1, env);
    expect(openRefused.status).toBe(403);
    expect(await openRefused.text()).toContain('MEDIA_FETCH_REQUIRED');

    // 0-page content returns READING_ONLY_NO_PAGES and isCompleted: false
    const zeroPageRes = await handleRecordStudentContentProgress(
      'cnt_zero_pages',
      stu1,
      new Request('https://example.test/p', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' }),
      env
    );
    const zeroPageJson = (await zeroPageRes.json()) as any;
    expect(zeroPageJson.progress.completionPolicy).toBe('READING_ONLY_NO_PAGES');
    expect(zeroPageJson.progress.isCompleted).toBe(false);
    expect(zeroPageJson.progress.disclaimer).toContain('توثيق جلب وفتح ملفات صفحات الدرس');

    // Viewing pg_1 issues receipt ONLY via media delivery; receipt is single-use and distinct-page deduplicated
    const issuedFirst = await issueMediaPageReceiptIfApplicable({
      db: db as any,
      env,
      userId: stu1.userId,
      mediaId: 'pg_1',
      requestedContentId: 'cnt_pages',
    });
    expect(issuedFirst?.viewReceipt).toBeTruthy();
    const firstView = await handleRecordLessonPageView(
      'cnt_pages',
      'pg_1',
      stu1,
      new Request('https://example.test/v', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ viewReceipt: issuedFirst!.viewReceipt }),
      }),
      env
    );
    expect(firstView.status).toBe(200);

    // Replaying the exact same single-use receipt must be rejected
    const replayReject = await handleRecordLessonPageView(
      'cnt_pages',
      'pg_1',
      stu1,
      new Request('https://example.test/v', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ viewReceipt: issuedFirst!.viewReceipt }),
      }),
      env
    );
    expect(replayReject.status).toBe(403);

    // Re-fetching pg_1 media and recording view counts as 1 distinct page (50% of 2 pages)
    const issuedSecond = await issueMediaPageReceiptIfApplicable({
      db: db as any,
      env,
      userId: stu1.userId,
      mediaId: 'pg_1',
      requestedContentId: 'cnt_pages',
    });
    const repeatPg1 = await (await handleRecordLessonPageView(
      'cnt_pages',
      'pg_1',
      stu1,
      new Request('https://example.test/v', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ viewReceipt: issuedSecond!.viewReceipt }),
      }),
      env
    )).json() as any;
    expect(repeatPg1.progress.viewedPagesCount).toBe(1);
    expect(repeatPg1.progress.progressPercent).toBe(50);

    // 2. Grading policies validation & immutable version snapshot + future availableFrom excluded from denominator
    const badPolicy = await handleUpsertGradingPolicy(
      null,
      admin,
      new Request('https://example.test/pol', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: 'خطأ', excellentMin: 80, veryGoodMin: 90, goodMin: 70, passMin: 50 }),
      }),
      env
    );
    expect(badPolicy.status).toBe(422);

    const goodPolicy = await handleUpsertGradingPolicy(
      null,
      teacher1,
      new Request('https://example.test/pol', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ groupId: 'g_10a', name: 'سياسة خاصة', excellentMin: 95, veryGoodMin: 85, goodMin: 70, passMin: 55 }),
      }),
      env
    );
    expect(goodPolicy.status).toBe(201);

    // Future homework (availableFrom in future) must NOT deflate submission/completion denominators!
    await handleCreateHomeworkV2(
      teacher1,
      new Request('https://example.test/hw-future', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'g_10a',
          subjectId: 'sub_math',
          title: 'واجب مستقبلي',
          dueDate: '2027-02-01',
          availableFrom: Date.now() + 86_400_000,
          kind: 'NOTEBOOK',
          status: 'PUBLISHED',
        }),
      }),
      env
    );
    const overviewRes = await (await handleGetTeacherReportsOverview(teacher1, new Request('https://example.test/ov'), env)).json() as any;
    expect(overviewRes.overview.publishedHomeworksCount).toBe(0);
    expect(overviewRes.overview.averagePercentage).toBeNull();
    expect(overviewRes.overview.submissionRate).toBeNull();
    expect(overviewRes.overview.lessonProgressDisclaimer).toBeTruthy();

    // Active homework captures v1 grading policy snapshot even after policy changes later!
    const activeHwRes = await (await handleCreateHomeworkV2(
      teacher1,
      new Request('https://example.test/hw-now', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'g_10a',
          subjectId: 'sub_math',
          title: 'واجب حالي',
          dueDate: '2026-12-30',
          kind: 'NOTEBOOK',
          status: 'PUBLISHED',
        }),
      }),
      env
    )).json() as any;
    // Update policy to lower thresholds AFTER homework published
    await handleUpsertGradingPolicy(
      null,
      teacher1,
      new Request('https://example.test/pol2', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ groupId: 'g_10a', name: 'سياسة ثانية', excellentMin: 85, veryGoodMin: 75, goodMin: 60, passMin: 50 }),
      }),
      env
    );
    const hwAnalytics = await (await handleGetTeacherHomeworkAnalytics(activeHwRes.homeworkId, teacher1, env)).json() as any;
    expect(hwAnalytics.gradingPolicySource).toBe('VERSION_SNAPSHOT');
    expect(hwAnalytics.thresholds.excellentMin).toBe(95);
  });

  it('rejects local device URIs and duplicate notebook images & blocks moderators/students from teacher APIs', async () => {
    const db = new HardeningTestDb();
    const env = { DB: db as any } as Env;

    const hwJson = (await (await handleCreateHomeworkV2(
      teacher1,
      new Request('https://example.test/hw-nb', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'g_10a',
          subjectId: 'sub_math',
          title: 'تسليم الدفتر',
          dueDate: '2026-12-30',
          kind: 'NOTEBOOK',
          status: 'PUBLISHED',
          allowMultipleFiles: true,
        }),
      }),
      env
    )).json()) as any;

    const localUriRes = await handleSubmitHandwrittenNotebookV2(
      hwJson.homeworkId,
      stu1,
      new Request('https://example.test/nb', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaUrls: ['content://media/external/images/media/42'] }),
      }),
      env
    );
    expect(localUriRes.status).toBe(422);
    expect((await localUriRes.json() as any).error.code).toBe('INVALID_MEDIA_URI');

    // Duplicate page by identical checksum across med_1 & med_2 rejected with 422 DUPLICATE_SUBMISSION_PAGES
    const dupChecksumRes = await handleSubmitHandwrittenNotebookV2(
      hwJson.homeworkId,
      stu1,
      new Request('https://example.test/nb', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaUrls: ['/api/v1/media/med_1', '/api/v1/media/med_2'] }),
      }),
      env
    );
    expect(dupChecksumRes.status).toBe(422);
    expect((await dupChecksumRes.json() as any).error.code).toBe('DUPLICATE_SUBMISSION_PAGES');

    // Moderator & student rejected from grading policy endpoint
    expect((await handleGetGradingPolicies(mod1, new Request('https://example.test/pol'), env)).status).toBe(403);
    expect((await handleGetGradingPolicies(stu1, new Request('https://example.test/pol'), env)).status).toBe(403);
  });
});
