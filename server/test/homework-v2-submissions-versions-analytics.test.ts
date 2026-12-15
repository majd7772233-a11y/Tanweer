import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  handleCreateHomeworkV2,
  handleGetHomeworkSubmissionsRoster,
  handleGetStudentHomeworkSubmissionDetail,
  handlePreviewDraftVersionV2,
  handlePublishDraftVersionV2,
  handleReviewStudentSubmission,
  handleTransitionHomeworkStatusV2,
  handleUpdateHomeworkV2,
} from '../src/services/homeworkV2Teacher';
import {
  handleCheckSubmissionMediaAccess,
  handleSaveAttemptDraftV2,
  handleStartOrResumeAttemptV2,
  handleSubmitAttemptV2,
  handleSubmitHandwrittenNotebookV2,
} from '../src/services/homeworkV2Student';
import {
  handleGetTeacherHomeworkAnalytics,
  handleGetTeacherReportsOverview,
  handleGetTeacherStudentsTable,
} from '../src/services/homeworkAnalytics';
import {
  handleOpenLessonPage,
  handleRecordLessonPageView,
  handleRecordStudentContentProgress,
  issueMediaPageReceiptIfApplicable,
} from '../src/services/lessonProgress';
import { handleUpdatePushToken } from '../src/services/devices';

class FullFlowV2Db {
  users: Record<string, { id: string; role: string; status: string; full_name: string; phone_number: string }> = {
    t1: { id: 't1', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. فيصل', phone_number: '7720001' },
    t2_other: { id: 't2_other', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. آخر', phone_number: '7720009' },
    stu_1: { id: 'stu_1', role: 'STUDENT', status: 'ACTIVE', full_name: 'أحمد علي', phone_number: '7720002' },
    stu_2: { id: 'stu_2', role: 'STUDENT', status: 'ACTIVE', full_name: 'بدر سالم', phone_number: '7720003' },
  };
  groupMembers = [
    { group_id: 'class_10_A', user_id: 't1', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 't2_other', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 'stu_1', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'class_10_A', user_id: 'stu_2', role: 'STUDENT', status: 'ACTIVE' },
  ];
  teacherAssignments = [
    { id: 'ta_1', teacher_id: 't1', group_id: 'class_10_A', subject_id: 'sub_math' },
    { id: 'ta_2', teacher_id: 't2_other', group_id: 'class_10_A', subject_id: 'sub_quran' },
  ];
  mediaBlobs: Record<string, { id: string; uploaded_by: string; mime_type: string; file_size: number; checksum: string }> = {
    med_stu1_p1: { id: 'med_stu1_p1', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 45000, checksum: 'sha_1' },
    med_stu1_p2: { id: 'med_stu1_p2', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 48000, checksum: 'sha_2' },
    med_stu1_p3: { id: 'med_stu1_p3', uploaded_by: 'stu_1', mime_type: 'image/jpeg', file_size: 51000, checksum: 'sha_3' },
  };
  homeworks: any[] = [];
  homeworkVersions: any[] = [];
  homeworkQuestions: any[] = [];
  homeworkOptions: any[] = [];
  homeworkKeys: any[] = [];
  homeworkAttempts: any[] = [];
  homeworkAnswers: any[] = [];
  homeworkHandwritten: any[] = [];
  homeworkSubmissionMedia: any[] = [];
  homeworkProgress: any[] = [];
  homeworkReviews: any[] = [];
  homeworkAnswerReviews: any[] = [];
  contents: any[] = [
    { id: 'cnt_1', group_id: 'class_10_A', status: 'PUBLISHED', views_count: 0, total_pages: 4 },
  ];
  contentMedia: any[] = [
    { id: 'cm_1', content_id: 'cnt_1', object_key: 'p1.jpg' },
    { id: 'cm_2', content_id: 'cnt_1', object_key: 'p2.jpg' },
    { id: 'cm_3', content_id: 'cnt_1', object_key: 'p3.jpg' },
    { id: 'cm_4', content_id: 'cnt_1', object_key: 'p4.jpg' },
  ];
  studentContentPageViews: any[] = [];
  studentContentProgress: any[] = [];
  lessonPageViewReceipts: any[] = [];
  homeworkPublishIdempotency: any[] = [];
  homeworkVersionPreviews: any[] = [];
  notifications: any[] = [];
  devices: any[] = [{ device_id: 'dev_stu1', user_id: 'stu_1', push_token: null, last_seen: 100 }];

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
        if (upper.includes('FROM GROUP_MEMBERS') && upper.includes('JOIN USERS U ON U.ID = GM.USER_ID') && upper.includes('WHERE GM.GROUP_ID = ? AND GM.USER_ID = ?')) {
          const [gid, uid] = values.map(String);
          const u = this.users[uid];
          return (u ? { id: u.id, full_name: u.full_name } : null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE GROUP_ID = ? AND USER_ID = ?')) {
          const [gid, uid] = values.map(String);
          const m = this.groupMembers.find(x => x.group_id === gid && x.user_id === uid && x.status === 'ACTIVE');
          return (m ? { role: m.role, status: m.status } : null) as T | null;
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
        if (upper.includes('FROM MEDIA_BLOBS WHERE ID = ?') && upper.includes('UPLOADED_BY')) {
          const m = this.mediaBlobs[String(values[0])];
          return (m ? { id: m.id, uploaded_by: m.uploaded_by } : null) as T | null;
        }
        if (upper.startsWith('SELECT MIME_TYPE, FILE_SIZE, CHECKSUM FROM MEDIA_BLOBS')) {
          return (this.mediaBlobs[String(values[0])] || null) as T | null;
        }
        if (upper.startsWith('SELECT ID FROM HOMEWORKS WHERE ID = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[0]));
          return (hw ? { id: hw.id } : null) as T | null;
        }
        if (
          (upper.includes('FROM HOMEWORKS') && upper.includes('WHERE ID = ?')) ||
          (upper.includes('FROM HOMEWORKS H') && upper.includes('WHERE H.ID = ?'))
        ) {
          return (this.homeworks.find(h => h.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS') && upper.includes('FROM HOMEWORK_HANDWRITTEN_SUBMISSIONS')) {
          const hwId = String(values[0]);
          const total =
            this.homeworkAttempts.filter(a => a.homework_id === hwId).length +
            this.homeworkHandwritten.filter(s => s.homework_id === hwId).length;
          return { total } as T;
        }
        if (upper.startsWith('SELECT COALESCE(MAX(VERSION_NUMBER), 0) AS MAX_VER')) {
          const hwId = String(values[0]);
          const vers = this.homeworkVersions.filter(v => v.homework_id === hwId);
          return { max_ver: vers.length ? Math.max(...vers.map(v => v.version_number)) : 0 } as T;
        }
        if (upper.startsWith('SELECT COALESCE(MAX(SUBMISSION_NUMBER), 0) AS MAX_NUM')) {
          const [hwId, stuId] = values.map(String);
          const subs = this.homeworkHandwritten.filter(s => s.homework_id === hwId && s.student_id === stuId);
          return { max_num: subs.length ? Math.max(...subs.map(s => s.submission_number)) : 0 } as T;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND IDEMPOTENCY_KEY = ?')) {
          const [hwId, stuId, key] = values.map(String);
          return (this.homeworkAttempts.find(a => a.homework_id === hwId && a.student_id === stuId && a.idempotency_key === key) || null) as T | null;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE ID = ? AND HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          const [id, hwId, stuId] = values.map(String);
          return (this.homeworkAttempts.find(a => a.id === id && a.homework_id === hwId && a.student_id === stuId) || null) as T | null;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND STATUS =')) {
          const [hwId, stuId] = values.map(String);
          return (this.homeworkAttempts.find(a => a.homework_id === hwId && a.student_id === stuId && a.status === 'IN_PROGRESS') || null) as T | null;
        }
        if (upper.startsWith('SELECT ID, STATUS, SUBMITTED_AT, IS_LATE FROM HOMEWORK_HANDWRITTEN_SUBMISSIONS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND IDEMPOTENCY_KEY = ?')) {
          const [hwId, stuId, key] = values.map(String);
          return (this.homeworkHandwritten.find(s => s.homework_id === hwId && s.student_id === stuId && s.idempotency_key === key) || null) as T | null;
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_HANDWRITTEN_SUBMISSIONS WHERE ID = ? AND HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          const [id, hwId, stuId] = values.map(String);
          return (this.homeworkHandwritten.find(s => s.id === id && s.homework_id === hwId && s.student_id === stuId) || null) as T | null;
        }
        if (upper.startsWith('SELECT STATUS FROM HOMEWORK_STUDENT_PROGRESS')) {
          return (this.homeworkProgress.find(p => p.homework_id === String(values[0]) && p.student_id === String(values[1])) || null) as T | null;
        }
        if (upper.startsWith('SELECT APPROVED_SCORE, MAX_SCORE FROM HOMEWORK_STUDENT_PROGRESS')) {
          return (this.homeworkProgress.find(p => p.homework_id === String(values[0]) && p.student_id === String(values[1])) || null) as T | null;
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
        if (upper.includes('FROM HOMEWORK_SUBMISSION_MEDIA HSM JOIN HOMEWORKS H ON H.ID = HSM.HOMEWORK_ID')) {
          const mId = String(values[0]);
          const mediaRow = this.homeworkSubmissionMedia.find(m => m.media_id === mId);
          if (!mediaRow) return null;
          const hw = this.homeworks.find(h => h.id === mediaRow.homework_id);
          return { student_id: mediaRow.student_id, group_id: mediaRow.group_id, subject_id: hw?.subject_id || 'sub_math' } as T;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ? AND HOMEWORK_ID = ? AND VERSION_STATUS =')) {
          return (this.homeworkVersions.find(
            v => v.id === String(values[0]) && v.homework_id === String(values[1]) && v.version_status === 'DRAFT'
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ? AND HOMEWORK_ID = ?')) {
          return (this.homeworkVersions.find(
            v => v.id === String(values[0]) && v.homework_id === String(values[1])
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ?')) {
          return (this.homeworkVersions.find(v => v.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_PUBLISH_IDEMPOTENCY')) {
          return (this.homeworkPublishIdempotency.find(
            x =>
              x.homework_id === String(values[0]) &&
              x.version_id === String(values[1]) &&
              x.idempotency_key === String(values[2])
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSION_PREVIEWS')) {
          const [hwId, verId, hash, previewedBy, minExp] = [
            String(values[0]),
            String(values[1]),
            String(values[2]),
            String(values[3]),
            Number(values[4]),
          ];
          return (this.homeworkVersionPreviews.find(
            p =>
              p.homework_id === hwId &&
              p.version_id === verId &&
              p.draft_hash === hash &&
              p.previewed_by === previewedBy &&
              Number(p.expires_at) > minExp
          ) || null) as T | null;
        }
        if (upper.includes('FROM CONTENTS C WHERE C.ID = ?') || upper.includes('FROM CONTENTS WHERE ID = ?')) {
          return (this.contents.find(c => c.id === String(values[0])) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const cnt = this.contentMedia.filter(m => m.content_id === String(values[0])).length;
          return { cnt } as T;
        }
        if (upper.startsWith('SELECT ID FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const [cid, p1, p2] = values.map(String);
          const found = this.contentMedia.find(m => m.content_id === cid && (m.id === p1 || m.object_key === p2));
          return (found ? { id: found.id } : null) as T | null;
        }
        if (upper.includes('FROM LESSON_PAGE_VIEW_RECEIPTS WHERE RECEIPT_ID = ?')) {
          const [rid, cid, pid, sid] = values.map(String);
          return (this.lessonPageViewReceipts.find(
            r => r.receipt_id === rid && r.content_id === cid && r.page_id === pid && r.student_id === sid
          ) || null) as T | null;
        }
        if (upper.startsWith('SELECT FIRST_VIEWED_AT, LAST_VERIFIED_PAGE_ID') || upper.startsWith('SELECT FIRST_VIEWED_AT, PROGRESS_PERCENT, VIEWED_PAGES_COUNT')) {
          return (this.studentContentProgress.find(
            p => p.content_id === String(values[0]) && p.student_id === String(values[1])
          ) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS TOTAL FROM CONTENTS')) {
          const cnt = this.contents.filter(c => c.group_id === String(values[0]) && c.status === 'PUBLISHED').length;
          return { total: cnt } as T;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM CONTENTS')) {
          const cnt = this.contents.filter(c => c.group_id === String(values[0]) && c.status === 'PUBLISHED').length;
          return { cnt } as T;
        }
        return null;
      },
      all: async <T = any>(): Promise<{ results: T[] }> => {
        if (upper.includes('FROM TEACHER_ASSIGNMENTS TA')) {
          const tid = String(values[0]);
          return {
            results: this.teacherAssignments
              .filter(a => a.teacher_id === tid)
              .map(a => ({
                group_id: a.group_id,
                group_name: 'العاشر أ',
                grade_id: 10,
                section_id: 'A',
                subject_id: a.subject_id,
                subject_name: 'الرياضيات',
                subject_icon: '📐',
                color_hex: '#00E5FF',
              })) as T[],
          };
        }
        if (upper.includes('FROM GROUP_MEMBERS GM JOIN USERS U ON U.ID = GM.USER_ID')) {
          const gid = String(values[0]);
          const results = this.groupMembers
            .filter(m => m.group_id === gid && m.status === 'ACTIVE')
            .filter(m => ['STUDENT', 'MEMBER'].includes(this.users[m.user_id]?.role || ''))
            .map(m => ({
              user_id: m.user_id,
              id: m.user_id,
              full_name: this.users[m.user_id].full_name,
              phone_number: this.users[m.user_id].phone_number,
              group_id: gid,
              group_name: 'العاشر أ',
            }));
          return { results: results as T[] };
        }
        if (
          (upper.includes('FROM HOMEWORKS H') && upper.includes("WHERE H.STATUS IN ('PUBLISHED', 'CLOSED')")) ||
          (upper.includes('FROM HOMEWORKS') && upper.includes("WHERE STATUS IN ('PUBLISHED', 'CLOSED')"))
        ) {
          const rows = this.homeworks
            .filter(h => ['PUBLISHED', 'CLOSED'].includes(h.status))
            .map(h => ({ ...h, subject_name: 'الرياضيات', color_hex: '#00E5FF' }));
          return { results: rows as T[] };
        }
        if (upper.includes('FROM HOMEWORK_QUESTIONS') && upper.includes('WHERE HOMEWORK_ID = ?')) {
          const hwId = String(values[0]);
          const vId = values.length > 1 && values[1] ? String(values[1]) : null;
          return {
            results: this.homeworkQuestions
              .filter(q => q.homework_id === hwId && (!vId || q.version_id === vId))
              .sort((a, b) => a.sort_order - b.sort_order) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTION_OPTIONS')) {
          return {
            results: this.homeworkOptions
              .filter(o => o.question_id === String(values[0]))
              .sort((a, b) => a.sort_order - b.sort_order) as T[],
          };
        }
        if (upper.startsWith('SELECT ATTEMPT_NUMBER, STATUS FROM HOMEWORK_ATTEMPTS')) {
          return {
            results: this.homeworkAttempts
              .filter(a => a.homework_id === String(values[0]) && a.student_id === String(values[1])) as T[],
          };
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          return {
            results: this.homeworkAttempts
              .filter(a => a.homework_id === String(values[0]) && a.student_id === String(values[1])) as T[],
          };
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ?')) {
          return {
            results: this.homeworkAttempts.filter(a => a.homework_id === String(values[0])) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_ANSWERS HA JOIN HOMEWORK_QUESTIONS HQ')) {
          const attId = String(values[0]);
          const rows = this.homeworkAnswers
            .filter(a => a.attempt_id === attId)
            .map(a => {
              const q = this.homeworkQuestions.find(x => x.id === a.question_id);
              return { ...a, prompt_text: q?.prompt_text || '', sort_order: q?.sort_order || 1, question_points: q?.points || 1 };
            });
          return { results: rows as T[] };
        }
        if (upper.includes('FROM HOMEWORK_ANSWERS HA JOIN HOMEWORK_ATTEMPTS ATT ON ATT.ID = HA.ATTEMPT_ID')) {
          const hwId = String(values[0]);
          const validAttempts = new Set(
            this.homeworkAttempts.filter(a => a.homework_id === hwId && a.status !== 'IN_PROGRESS').map(a => a.id)
          );
          return { results: this.homeworkAnswers.filter(a => validAttempts.has(a.attempt_id)) as T[] };
        }
        if (upper.startsWith('SELECT QUESTION_ID, ANSWER_PAYLOAD_JSON FROM HOMEWORK_ANSWERS')) {
          return {
            results: this.homeworkAnswers.filter(a => a.attempt_id === String(values[0])) as T[],
          };
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_HANDWRITTEN_SUBMISSIONS')) {
          return {
            results: this.homeworkHandwritten
              .filter(s => s.homework_id === String(values[0]) && s.student_id === String(values[1])) as T[],
          };
        }
        if (upper.startsWith('SELECT STUDENT_ID, COUNT(*) AS CNT FROM HOMEWORK_SUBMISSION_MEDIA')) {
          const hwId = String(values[0]);
          const counts = new Map<string, number>();
          for (const m of this.homeworkSubmissionMedia.filter(x => x.homework_id === hwId)) {
            counts.set(m.student_id, (counts.get(m.student_id) || 0) + 1);
          }
          return {
            results: Array.from(counts.entries()).map(([student_id, cnt]) => ({ student_id, cnt })) as T[],
          };
        }
        if (upper.startsWith('SELECT ID, MEDIA_ID, URL, PAGE_ORDER, MIME_TYPE, FILE_SIZE FROM HOMEWORK_SUBMISSION_MEDIA')) {
          return {
            results: this.homeworkSubmissionMedia
              .filter(m => m.submission_id === String(values[0]))
              .sort((a, b) => a.page_order - b.page_order) as T[],
          };
        }
        if (upper.startsWith('SELECT * FROM HOMEWORK_REVIEWS')) {
          return {
            results: this.homeworkReviews.filter(r => r.homework_id === String(values[0]) && r.student_id === String(values[1])) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_STUDENT_PROGRESS') && upper.includes('WHERE HOMEWORK_ID IN')) {
          const hwSet = new Set(values.map(String));
          return { results: this.homeworkProgress.filter(p => hwSet.has(p.homework_id)) as T[] };
        }
        if (upper.includes('FROM HOMEWORK_STUDENT_PROGRESS WHERE HOMEWORK_ID = ?')) {
          return { results: this.homeworkProgress.filter(p => p.homework_id === String(values[0])) as T[] };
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
                group_id: c?.group_id || 'class_10_A',
                status: c?.status || 'PUBLISHED',
              };
            });
          return { results: rows as T[] };
        }
        if (upper.includes('FROM STUDENT_CONTENT_PAGE_VIEWS SPV JOIN CONTENT_MEDIA CM')) {
          const [cid, sid] = values.map(String);
          const validIds = new Set(this.contentMedia.filter(m => m.content_id === cid).map(m => m.id));
          const rows = this.studentContentPageViews
            .filter(v =>
              v.content_id === cid &&
              v.student_id === sid &&
              validIds.has(v.page_id) &&
              (!upper.includes('PROOF_VERSION') || (Number(v.proof_version ?? 0) >= 2 && Boolean(v.receipt_id)))
            )
            .map(v => ({ page_id: v.page_id }));
          return { results: rows as T[] };
        }
        if (upper.startsWith('SELECT CONTENT_ID, PAGE_ID FROM STUDENT_CONTENT_PAGE_VIEWS')) {
          return { results: this.studentContentPageViews.filter(v => v.group_id === String(values[0]) && v.student_id === String(values[1])) as T[] };
        }
        if (upper.startsWith('SELECT ID FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const cid = String(values[0]);
          const targets = new Set(values.slice(1).map(String));
          return {
            results: this.contentMedia.filter(m => m.content_id === cid && (targets.has(m.id) || targets.has(m.object_key))) as T[],
          };
        }
        if (upper.startsWith('SELECT STUDENT_ID, GROUP_ID, IS_COMPLETED, PROGRESS_PERCENT FROM STUDENT_CONTENT_PROGRESS')) {
          return { results: this.studentContentProgress as T[] };
        }
        if (upper.startsWith('SELECT STUDENT_ID, COUNT(*) AS DONE_CNT FROM STUDENT_CONTENT_PROGRESS')) {
          const gid = String(values[0]);
          const map = new Map<string, number>();
          for (const p of this.studentContentProgress.filter(x => x.group_id === gid && x.is_completed === 1)) {
            map.set(p.student_id, (map.get(p.student_id) || 0) + 1);
          }
          return { results: Array.from(map.entries()).map(([student_id, done_cnt]) => ({ student_id, done_cnt })) as T[] };
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS')) {
          return {
            results: this.homeworkVersions
              .filter(v => v.homework_id === String(values[0]))
              .sort((a, b) => Number(b.version_number) - Number(a.version_number)) as T[],
          };
        }
        return { results: [] };
      },
      run: async () => {
        if (upper.startsWith('INSERT INTO HOMEWORKS')) {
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
          this.homeworkQuestions.push({
            id: values[0],
            homework_id: values[1],
            version_id: values[2],
            sort_order: values[3],
            question_type: values[4],
            prompt_text: values[5],
            points: values[8],
            config_json: values[10],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_OPTIONS')) {
          this.homeworkOptions.push({
            id: values[0],
            question_id: values[1],
            option_key: values[2],
            option_text: values[3],
            right_id: values[4],
            right_text: values[5],
            sort_order: values[6],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_KEYS')) {
          this.homeworkKeys.push({
            id: values[0],
            question_id: values[1],
            answer_mode: values[2],
            key_json: values[3],
            rubric_points_json: values[4],
            accepted_alternates_json: values[5],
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
            created_by: values[20],
            created_at: values[21],
            group_id: values[22],
            subject_id: values[23],
            available_from: values[24],
            media_urls_json: values[26],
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
        } else if (upper.startsWith('UPDATE HOMEWORK_VERSIONS SET TITLE = ?') && upper.includes("VERSION_STATUS = 'PUBLISHED'")) {
          const ver = this.homeworkVersions.find(v => v.id === String(values[25]) && v.homework_id === String(values[26]));
          if (ver) {
            ver.title = values[0];
            ver.details = values[1];
            ver.kind = values[2];
            ver.due_date = values[3];
            ver.due_at = values[4];
            ver.available_from = values[5];
            ver.duration_minutes = values[6];
            ver.max_attempts = values[7];
            ver.allow_retry = values[8];
            ver.allow_late_submission = values[9];
            ver.shuffle_questions = values[10];
            ver.shuffle_options = values[11];
            ver.result_visibility = values[12];
            ver.show_correct_answers_after_close = values[13];
            ver.allow_resubmission = values[14];
            ver.allow_multiple_files = values[15];
            ver.total_points = values[16];
            ver.media_urls_json = values[17];
            ver.grading_policy_id = values[18];
            ver.grading_policy_snapshot_json = values[19];
            ver.version_status = 'PUBLISHED';
            ver.publish_reason = values[20];
            ver.published_by = values[21];
            ver.published_at = values[22];
            ver.snapshot_json = values[23];
            ver.updated_at = values[24];
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_VERSIONS SET TITLE = ?')) {
          const ver = this.homeworkVersions.find(v => v.id === String(values[23]));
          if (ver) {
            ver.title = values[0];
            ver.details = values[1];
            ver.kind = values[2];
            ver.due_date = values[3];
            ver.total_points = values[16];
            ver.snapshot_json = values[21];
            ver.updated_at = values[22];
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET DRAFT_VERSION_ID = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[2]));
          if (hw) {
            hw.draft_version_id = values[0];
            hw.updated_at = values[1];
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET TITLE = ?') && upper.includes("STATUS = 'PUBLISHED'")) {
          const hw = this.homeworks.find(h => h.id === String(values[22]));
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
            hw.publish_lock_token = null;
            hw.publish_lock_expires_at = null;
            hw.updated_at = values[21];
          }
        } else if (upper.startsWith("UPDATE HOMEWORKS SET STATUS = 'PUBLISHED'")) {
          const hw = this.homeworks.find(h => h.id === String(values[4]));
          if (hw) {
            hw.status = 'PUBLISHED';
            hw.total_points = values[0];
            hw.published_at = hw.published_at ?? values[1];
            hw.published_version_id = values[2];
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET STATUS = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[values.length - 1]));
          if (hw) hw.status = values[0];
        } else if (upper.startsWith('UPDATE HOMEWORKS SET TITLE = ?')) {
          const hw = this.homeworks.find(h => h.id === String(values[19]));
          if (hw) {
            hw.title = values[0];
            hw.due_date = values[2];
            hw.total_points = values[17];
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_QUESTIONS SET VERSION_ID = ?')) {
          const [verId, _updAt, hwId] = [String(values[0]), Number(values[1]), String(values[2])];
          for (const q of this.homeworkQuestions) {
            if (q.homework_id === hwId && (!q.version_id || q.version_id === '')) q.version_id = verId;
          }
        } else if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = ?')) {
          const lockToken = String(values[0]);
          const lockExp = Number(values[1]);
          const now = Number(values[2]);
          const hwId = String(values[3]);
          const hw = this.homeworks.find(h => h.id === hwId);
          if (!hw) return { success: true, meta: { changes: 0 } };
          if (upper.includes('AND STATUS = ?') && hw.status !== String(values[4])) {
            return { success: true, meta: { changes: 0 } };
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
        } else if (upper.startsWith('INSERT OR IGNORE INTO HOMEWORK_PUBLISH_IDEMPOTENCY')) {
          const existingIdx = this.homeworkPublishIdempotency.findIndex(
            x => x.homework_id === values[0] && x.version_id === values[1] && x.idempotency_key === values[2]
          );
          if (existingIdx < 0) {
            this.homeworkPublishIdempotency.push({
              homework_id: values[0],
              version_id: values[1],
              idempotency_key: values[2],
              response_json: values[3] ?? '{}',
              status: values[4] ?? 'PROCESSING',
              created_at: values[5] ?? Date.now(),
              updated_at: values[6] ?? values[5] ?? Date.now(),
            });
            return { success: true, meta: { changes: 1 } };
          }
          return { success: true, meta: { changes: 0 } };
        } else if (upper.startsWith('UPDATE HOMEWORK_PUBLISH_IDEMPOTENCY SET STATUS')) {
          const entry = this.homeworkPublishIdempotency.find(
            x => x.homework_id === values[2] && x.version_id === values[3] && x.idempotency_key === values[4]
          );
          if (entry) {
            entry.status = 'COMPLETED';
            entry.response_json = values[0];
            entry.updated_at = values[1];
            return { success: true, meta: { changes: 1 } };
          }
          return { success: true, meta: { changes: 0 } };
        } else if (upper.startsWith('DELETE FROM HOMEWORK_PUBLISH_IDEMPOTENCY')) {
          const before = this.homeworkPublishIdempotency.length;
          this.homeworkPublishIdempotency = this.homeworkPublishIdempotency.filter(
            x => !(x.homework_id === values[0] && x.version_id === values[1] && x.idempotency_key === values[2])
          );
          return { success: true, meta: { changes: before - this.homeworkPublishIdempotency.length } };
        } else if (upper.startsWith('INSERT INTO HOMEWORK_VERSION_PREVIEWS')) {
          const row = {
            homework_id: values[0],
            version_id: values[1],
            draft_hash: values[2],
            preview_token: values[3],
            previewed_by: values[4],
            previewed_at: values[5],
            expires_at: values[6],
          };
          const idx = this.homeworkVersionPreviews.findIndex(
            p => p.homework_id === row.homework_id && p.version_id === row.version_id && p.draft_hash === row.draft_hash
          );
          if (idx >= 0) this.homeworkVersionPreviews[idx] = row;
          else this.homeworkVersionPreviews.push(row);
        } else if (upper.startsWith('INSERT OR IGNORE INTO USER_NOTIFICATIONS')) {
          const key = `${values[1]}::${values[2]}::${values[5]}::${values[8]}`;
          if (!this.notifications.some(n => `${n.user_id}::${n.type}::${n.related_id}::${n.dedupe_key}` === key)) {
            this.notifications.push({
              id: values[0],
              user_id: values[1],
              type: values[2],
              title: values[3],
              body: values[4],
              related_id: values[5],
              group_id: values[7],
              dedupe_key: values[8],
            });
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
            question_order_json: values[6],
            option_orders_json: values[7],
            started_at: values[8],
            expires_at: values[9],
            max_score: values[10],
          });
        } else if (upper.startsWith('UPDATE HOMEWORK_ATTEMPTS SET STATUS = ?')) {
          const att = this.homeworkAttempts.find(a => a.id === String(values[11]));
          if (att) {
            att.status = values[0];
            att.submitted_at = values[1];
            att.is_late = values[2];
            att.auto_score = values[3];
            att.final_score = values[4];
            att.max_score = values[5];
            att.percentage = values[6];
            att.review_status = values[7];
            att.grading_status = values[8];
            att.idempotency_key = values[9] ?? att.idempotency_key;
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
          if (values.length >= 21) {
            if (existing?.is_teacher_locked === 1) {
              existing.updated_at = values[20];
            } else {
              const row = {
                id: existing?.id || values[0],
                attempt_id: values[1],
                question_id: values[2],
                question_type: values[3],
                original_answer_text: values[4],
                normalized_answer_text: values[5],
                selected_ids_json: values[6],
                answer_payload_json: values[7],
                similarity_score: values[8],
                auto_decision: values[9],
                decision_reason: values[10],
                auto_score: values[11],
                awarded_score: values[12],
                max_score: values[13],
                needs_review: values[14],
                matched_alternate_text: values[15],
                matched_keywords_json: values[16],
                achieved_points_json: values[17],
                missing_points_json: values[18],
                has_semantic_conflict: values[19],
                is_teacher_locked: 0,
                updated_at: values[20],
              };
              if (existing) Object.assign(existing, row);
              else this.homeworkAnswers.push(row);
            }
          } else {
            const row = {
              id: existing?.id || values[0],
              attempt_id: values[1],
              question_id: values[2],
              question_type: values[3],
              original_answer_text: values[4],
              selected_ids_json: values[5],
              answer_payload_json: values[6],
              max_score: values[7],
            };
            if (existing) Object.assign(existing, row);
            else this.homeworkAnswers.push(row);
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_ANSWERS SET AWARDED_SCORE = ?')) {
          const ans = this.homeworkAnswers.find(a => a.id === String(values[5]));
          if (ans) {
            ans.awarded_score = values[0];
            ans.needs_review = 0;
            ans.review_note = values[3];
            ans.is_teacher_locked = 1;
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_HANDWRITTEN_SUBMISSIONS')) {
          this.homeworkHandwritten.push({
            id: values[0],
            homework_id: values[1],
            version_id: values[2],
            student_id: values[3],
            group_id: values[4],
            submission_number: values[6],
            status: 'SUBMITTED',
            student_note: values[7],
            is_late: values[8],
            submitted_at: values[9],
            max_score: values[10],
            awarded_score: null, // strictly NULL on upload
            idempotency_key: values[11],
          });
        } else if (upper.startsWith('UPDATE HOMEWORK_HANDWRITTEN_SUBMISSIONS SET STATUS = \'RETURNED\'')) {
          const sub = this.homeworkHandwritten.find(s => s.id === String(values[6]));
          if (sub) {
            sub.status = 'RETURNED';
            sub.returned_reason = values[0];
            sub.teacher_feedback = values[1];
            sub.pages_to_retake_json = values[2];
          }
        } else if (upper.startsWith('UPDATE HOMEWORK_HANDWRITTEN_SUBMISSIONS SET STATUS = \'GRADED\'')) {
          const sub = this.homeworkHandwritten.find(s => s.id === String(values[6]));
          if (sub) {
            sub.status = 'GRADED';
            sub.max_score = values[0];
            sub.awarded_score = values[1];
            sub.teacher_feedback = values[2];
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_SUBMISSION_MEDIA')) {
          this.homeworkSubmissionMedia.push({
            id: values[0],
            submission_id: values[1],
            homework_id: values[2],
            student_id: values[3],
            group_id: values[4],
            media_id: values[5],
            url: values[6],
            page_order: values[7],
            mime_type: values[8],
            file_size: values[9],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_STUDENT_PROGRESS')) {
          const hwId = String(values[0]);
          const stuId = String(values[1]);
          let prog = this.homeworkProgress.find(p => p.homework_id === hwId && p.student_id === stuId);
          if (!prog) {
            prog = { homework_id: hwId, student_id: stuId, group_id: values[2], attempts_used: 0 };
            this.homeworkProgress.push(prog);
          }
          if (upper.includes("VALUES (?, ?, ?, 'RETURNED'")) {
            prog.status = 'RETURNED';
            prog.review_status = 'RETURNED';
            prog.approved_score = null;
            prog.approved_percentage = null;
          } else if (upper.includes("VALUES (?, ?, ?, 'GRADED'")) {
            prog.status = 'GRADED';
            prog.approved_at = values[3];
            prog.approved_score = values[4];
            prog.max_score = values[5];
            prog.approved_percentage = values[6];
            prog.review_status = 'APPROVED';
          } else if (upper.includes("VALUES (?, ?, ?, 'SUBMITTED'")) {
            prog.status = 'SUBMITTED';
            prog.submitted_at = values[6];
            prog.approved_score = null;
            prog.approved_percentage = null;
            prog.max_score = values[7];
            prog.is_late = values[8];
            prog.review_status = 'PENDING_REVIEW';
            prog.latest_submission_id = values[9];
          } else if (upper.includes("VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            prog.status = values[3];
            prog.submitted_at = values[7];
            prog.approved_at = values[8];
            prog.approved_score = values[9];
            prog.max_score = values[10];
            prog.approved_percentage = values[11];
            prog.is_late = values[12];
            prog.attempts_used = (prog.attempts_used || 0) + 1;
            prog.review_status = values[14];
          }
        } else if (upper.startsWith('INSERT INTO HOMEWORK_REVIEWS')) {
          this.homeworkReviews.push({
            id: values[0],
            homework_id: values[1],
            student_id: values[2],
            attempt_id: values[3],
            submission_id: values[4],
            reviewer_id: values[5],
            reviewer_role: values[6],
            action: values[7],
            previous_score: values[8],
            new_score: values[9],
            feedback: values[10],
            reason: values[11],
          });
        } else if (upper.startsWith('INSERT INTO HOMEWORK_ANSWER_REVIEWS')) {
          this.homeworkAnswerReviews.push({
            id: values[0],
            answer_id: values[1],
            previous_score: values[4],
            new_score: values[5],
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
            existing.last_viewed_at = values[5];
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
          if (existing) {
            existing.last_viewed_at = values[4];
            existing.progress_percent = Number(values[5]);
            existing.viewed_pages_count = Number(values[6]);
            existing.total_pages_count = Number(values[7]);
            existing.is_completed = Number(values[8]);
            existing.completed_at = existing.completed_at ?? values[9];
            existing.completion_method = values[10];
            existing.progress_stage = values[11];
            existing.completion_policy = values[12];
            existing.last_verified_page_id = values[13] ?? existing.last_verified_page_id;
          } else {
            this.studentContentProgress.push({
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
            });
          }
        } else if (upper.startsWith('UPDATE CONTENTS SET VIEWS_COUNT')) {
          const cnt = this.contents.find(c => c.id === String(values[0]));
          if (cnt) cnt.views_count++;
        } else if (upper.startsWith('UPDATE DEVICES SET PUSH_TOKEN')) {
          const dev = this.devices.find(d => d.user_id === String(values[2]) && d.device_id === String(values[3]));
          if (dev) dev.push_token = values[0];
        }
        return { success: true, meta: { changes: 1 } };
      },
    };
    return stmt;
  }

  async batch(stmts: any[]) {
    const res = [];
    for (const s of stmts) res.push(await s.run());
    return res;
  }
}

const teacher: UserContext = {
  userId: 't1',
  phoneNumber: '7720001',
  fullName: 'أ. فيصل',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
  deviceId: 'dev_t1',
};
const otherTeacher: UserContext = {
  userId: 't2_other',
  phoneNumber: '7720009',
  fullName: 'أ. آخر',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};
const student1: UserContext = {
  userId: 'stu_1',
  phoneNumber: '7720002',
  fullName: 'أحمد علي',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
  deviceId: 'dev_stu1',
};
const student2: UserContext = {
  userId: 'stu_2',
  phoneNumber: '7720003',
  fullName: 'بدر سالم',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
};

describe('Homework v2 End-to-End Versioning, Notebook ACL, Analytics & Lesson Progress', () => {
  it('supports idempotent quiz submission, closed rejection, and immutable homework_versions on teacher edit', async () => {
    const db = new FullFlowV2Db();
    const env = { DB: db as any } as Env;

    const createRes = await handleCreateHomeworkV2(
      teacher,
      new Request('https://example.test/api/v1/teacher/homeworks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'جبر المصفوفات',
          dueDate: '2026-12-30',
          kind: 'INTERACTIVE',
          status: 'PUBLISHED',
          resultVisibility: 'IMMEDIATE',
          questions: [
            {
              questionType: 'MCQ',
              promptText: '2 + 3 = ?',
              points: 10,
              options: [
                { optionText: '5', isCorrect: true },
                { optionText: '6', isCorrect: false },
              ],
            },
          ],
        }),
      }),
      env
    );
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as any;
    const hwId = created.homeworkId as string;
    const v1Id = created.publishedVersionId as string;

    // Targeted notification dispatched to active students in class_10_A (stu_1 & stu_2)
    expect(db.notifications.filter(n => n.type === 'HOMEWORK_PUBLISHED')).toHaveLength(2);

    // Student starts attempt -> saves draft -> submits with Idempotency-Key
    const startRes = await handleStartOrResumeAttemptV2(hwId, student1, env);
    const startJson = (await startRes.json()) as any;
    const attemptId = startJson.attempt.id as string;
    const qId = startJson.questions[0].id as string;
    const optCorrectId = startJson.questions[0].options.find((o: any) => o.optionText === '5').id as string;

    const draftRes = await handleSaveAttemptDraftV2(
      hwId,
      attemptId,
      student1,
      new Request('https://example.test/draft', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ answers: [{ questionId: qId, payload: { selectedIds: [optCorrectId] } }] }),
      }),
      env
    );
    expect(draftRes.status).toBe(200);

    const submitReq = () =>
      new Request('https://example.test/submit', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'idem_quiz_1' },
        body: JSON.stringify({}),
      });
    const sub1 = await handleSubmitAttemptV2(hwId, attemptId, student1, submitReq(), env);
    expect(sub1.status).toBe(200);
    const sub1Json = (await sub1.json()) as any;
    expect(sub1Json.finalScore).toBe(10);
    expect(sub1Json.percentage).toBe(100);

    // Duplicate retry with same Idempotency-Key returns replay without error or extra attempt
    const subReplay = await handleSubmitAttemptV2(hwId, attemptId, student1, submitReq(), env);
    expect(subReplay.status).toBe(200);
    const subReplayJson = (await subReplay.json()) as any;
    expect(subReplayJson.idempotentReplay).toBe(true);

    // Teacher edits published homework -> stages DRAFT version without altering active v1 until previewed & published!
    const updateRes = await handleUpdateHomeworkV2(
      hwId,
      teacher,
      new Request('https://example.test/upd', {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          title: 'جبر المصفوفات - محدث',
          questions: [
            {
              questionType: 'MCQ',
              promptText: '10 + 10 = ?',
              points: 20,
              options: [
                { optionText: '20', isCorrect: true },
                { optionText: '15', isCorrect: false },
              ],
            },
          ],
        }),
      }),
      env
    );
    expect(updateRes.status).toBe(200);
    const updJson = (await updateRes.json()) as any;
    expect(updJson.stagedDraft).toBe(true);
    expect(updJson.publishedVersionId).toBe(v1Id);
    expect(db.homeworkVersions).toHaveLength(2);

    // Attempting to publish v2 while attempts exist WITHOUT previewing must be blocked (409 PREVIEW_REQUIRED_BEFORE_PUBLISH)
    const unpreviewedPubRes = await handlePublishDraftVersionV2(
      hwId,
      teacher,
      new Request('https://example.test/pub-v2-unpreviewed', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ publishReason: 'محاولة بدون معاينة' }),
      }),
      env
    );
    expect(unpreviewedPubRes.status).toBe(409);

    // Teacher previews staged draft (keys stripped) then explicitly publishes v2 with previewToken
    const previewRes = await handlePreviewDraftVersionV2(hwId, teacher, env);
    expect(previewRes.status).toBe(200);
    const previewJson = (await previewRes.json()) as any;
    expect(previewJson.draftVersion.versionNumber).toBe(2);
    expect(previewJson.studentPreviewQuestions[0].promptText).toBe('10 + 10 = ?');
    expect(previewJson.previewToken).toBeTruthy();

    const pubV2Res = await handlePublishDraftVersionV2(
      hwId,
      teacher,
      new Request('https://example.test/pub-v2', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'pub_v2_idem' },
        body: JSON.stringify({
          publishReason: 'تصحيح صياغة السؤال',
          previewToken: previewJson.previewToken,
        }),
      }),
      env
    );
    expect(pubV2Res.status).toBe(200);
    const pubV2Json = (await pubV2Res.json()) as any;
    expect(pubV2Json.publishedVersionId).not.toBe(v1Id);
    expect(pubV2Json.versionNumber).toBe(2);
    expect(db.homeworkVersions.find(v => v.id === v1Id)?.version_status).toBe('SUPERSEDED');

    // Old attempt still references v1 and keeps its 10/10 score untouched!
    expect(db.homeworkAttempts[0].version_id).toBe(v1Id);
    expect(db.homeworkAttempts[0].final_score).toBe(10);

    // Close homework -> blocks new attempt start for student 2
    const closeRes = await handleTransitionHomeworkStatusV2(hwId, 'CLOSED', teacher, env);
    expect(closeRes.status).toBe(200);
    const blockedStart = await handleStartOrResumeAttemptV2(hwId, student2, env);
    expect(blockedStart.status).toBe(403);
  });

  it('enforces multi-page handwritten notebook upload without auto-grade, strict submission media ACL, return/resubmit, and manual review', async () => {
    const db = new FullFlowV2Db();
    const env = { DB: db as any } as Env;

    const createRes = await handleCreateHomeworkV2(
      teacher,
      new Request('https://example.test/create', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'حل تمارين الكتاب في الدفتر',
          dueDate: '2026-12-30',
          kind: 'NOTEBOOK',
          status: 'PUBLISHED',
          allowMultipleFiles: true,
        }),
      }),
      env
    );
    const { homeworkId } = (await createRes.json()) as any;

    const nbRes = await handleSubmitHandwrittenNotebookV2(
      homeworkId,
      student1,
      new Request('https://example.test/nb', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'nb_1' },
        body: JSON.stringify({
          mediaUrls: ['/api/v1/media/med_stu1_p1', '/api/v1/media/med_stu1_p2'],
          studentNote: 'تم الحل بخط واضح',
        }),
      }),
      env
    );
    expect(nbRes.status).toBe(201);
    const nbJson = (await nbRes.json()) as any;
    expect(nbJson.status).toBe('SUBMITTED');
    expect(nbJson.pagesCount).toBe(2);
    expect(nbJson.awardedScore).toBeNull(); // Zero auto-grading!

    // Strict media isolation ACL on homework_submission_media
    const peerAccess = await handleCheckSubmissionMediaAccess('med_stu1_p1', student2, db as any);
    expect(peerAccess).toEqual({ isSubmissionMedia: true, allowed: false });

    const unassignedTeacherAccess = await handleCheckSubmissionMediaAccess('med_stu1_p1', otherTeacher, db as any);
    expect(unassignedTeacherAccess).toEqual({ isSubmissionMedia: true, allowed: false });

    const ownerAccess = await handleCheckSubmissionMediaAccess('med_stu1_p1', student1, db as any);
    expect(ownerAccess).toEqual({ isSubmissionMedia: true, allowed: true });

    const assignedTeacherAccess = await handleCheckSubmissionMediaAccess('med_stu1_p1', teacher, db as any);
    expect(assignedTeacherAccess).toEqual({ isSubmissionMedia: true, allowed: true });

    // Teacher returns submission for revision -> notifies student1 -> student1 resubmits 3 pages -> teacher grades 18/20
    const returnRes = await handleReviewStudentSubmission(
      homeworkId,
      'stu_1',
      teacher,
      new Request('https://example.test/review', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          action: 'RETURN_FOR_REVISION',
          submissionId: nbJson.submissionId,
          reason: 'الصفحة الثانية غير واضحة',
        }),
      }),
      env
    );
    expect(returnRes.status).toBe(200);
    expect(db.notifications.some(n => n.type === 'HOMEWORK_RETURNED' && n.user_id === 'stu_1')).toBe(true);

    const resubRes = await handleSubmitHandwrittenNotebookV2(
      homeworkId,
      student1,
      new Request('https://example.test/nb2', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'nb_2' },
        body: JSON.stringify({
          mediaUrls: ['/api/v1/media/med_stu1_p1', '/api/v1/media/med_stu1_p2', '/api/v1/media/med_stu1_p3'],
        }),
      }),
      env
    );
    expect(resubRes.status).toBe(201);
    const resubJson = (await resubRes.json()) as any;
    expect(resubJson.submissionNumber).toBe(2);

    const gradeRes = await handleReviewStudentSubmission(
      homeworkId,
      'stu_1',
      teacher,
      new Request('https://example.test/grade', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          action: 'APPROVE',
          submissionId: resubJson.submissionId,
          awardedScore: 9,
          maxScore: 99, // Server ignores arbitrary client maxScore and enforces stored submission max_score = 10
          feedback: 'أحسنت',
        }),
      }),
      env
    );
    expect(gradeRes.status).toBe(200);
    const gradeJson = (await gradeRes.json()) as any;
    expect(gradeJson.maxScore).toBe(10);
    expect(gradeJson.approvedPercentage).toBe(90);
    expect(db.notifications.some(n => n.type === 'HOMEWORK_GRADED' && n.user_id === 'stu_1')).toBe(true);

    // Submissions roster & detail verification
    const rosterRes = await handleGetHomeworkSubmissionsRoster(
      homeworkId,
      teacher,
      new Request(`https://example.test/roster?page=1&pageSize=10`),
      env
    );
    const rosterJson = (await rosterRes.json()) as any;
    expect(rosterJson.totalCount).toBe(2);
    expect(rosterJson.submissions.find((s: any) => s.studentId === 'stu_1').approvedPercentage).toBe(90);
    expect(rosterJson.submissions.find((s: any) => s.studentId === 'stu_2').approvedPercentage).toBeNull();

    const detailRes = await handleGetStudentHomeworkSubmissionDetail(homeworkId, 'stu_1', teacher, env);
    expect(detailRes.status).toBe(200);
    const detailJson = (await detailRes.json()) as any;
    expect(detailJson.handwrittenSubmissions).toHaveLength(2);
    expect(detailJson.reviews).toHaveLength(2);
  });

  it('tracks per-student lesson progress separately, excludes ungraded from averages, and registers push token', async () => {
    const db = new FullFlowV2Db();
    const env = { DB: db as any, LESSON_PROGRESS_RECEIPT_SECRET: 'test-lesson-secret' } as Env;

    // 1. Server-verified individual lesson progress for stu_1: spoofed client counts are IGNORED, only media-delivered pages count!
    const spoofedRes = await handleRecordStudentContentProgress(
      'cnt_1',
      student1,
      new Request('https://example.test/progress', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ viewedPagesCount: 99, totalPagesCount: 4, progressPercent: 100, explicitComplete: true }),
      }),
      env
    );
    expect(spoofedRes.status).toBe(200);
    const spoofedJson = (await spoofedRes.json()) as any;
    expect(spoofedJson.progress.isCompleted).toBe(false);
    expect(spoofedJson.progress.progressPercent).toBe(0);
    expect(spoofedJson.progress.viewedPagesCount).toBe(0);

    // /open refuses to mint receipts directly; student receives receipts only upon verified media fetch
    const openRefused = await handleOpenLessonPage('cnt_1', 'cm_1', student1, env);
    expect(openRefused.status).toBe(403);

    let lpJson: any = null;
    for (const pid of ['cm_1', 'cm_2', 'cm_3', 'cm_4']) {
      const issued = await issueMediaPageReceiptIfApplicable({
        db: db as any,
        env,
        userId: student1.userId,
        mediaId: pid,
        requestedContentId: 'cnt_1',
      });
      expect(issued?.viewReceipt).toBeTruthy();
      const lpRes = await handleRecordLessonPageView(
        'cnt_1',
        pid,
        student1,
        new Request('https://example.test/view', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewReceipt: issued!.viewReceipt }),
        }),
        env
      );
      expect(lpRes.status).toBe(200);
      lpJson = await lpRes.json();
    }
    expect(lpJson.progress.isCompleted).toBe(true);
    expect(lpJson.progress.progressPercent).toBe(100);
    expect(lpJson.progress.viewedPagesCount).toBe(4);
    expect(db.contents[0].views_count).toBe(1);

    // 2. Homework with ONLY stu_1 graded (90%), stu_2 ungraded -> average MUST be 90% (NEVER (90+0)/2 = 45%)!
    const createRes = await handleCreateHomeworkV2(
      teacher,
      new Request('https://example.test/create', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'تحليل الدرجات',
          dueDate: '2026-12-30',
          kind: 'NOTEBOOK',
          status: 'PUBLISHED',
        }),
      }),
      env
    );
    const { homeworkId } = (await createRes.json()) as any;

    const sub = await handleSubmitHandwrittenNotebookV2(
      homeworkId,
      student1,
      new Request('https://example.test/nb', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaUrls: ['/api/v1/media/med_stu1_p1'] }),
      }),
      env
    );
    const { submissionId } = (await sub.json()) as any;
    await handleReviewStudentSubmission(
      homeworkId,
      'stu_1',
      teacher,
      new Request('https://example.test/grade', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'APPROVE', submissionId, awardedScore: 9, maxScore: 10 }),
      }),
      env
    );

    const overviewRes = await handleGetTeacherReportsOverview(
      teacher,
      new Request('https://example.test/api/v1/teacher/reports/overview'),
      env
    );
    const overview = (await overviewRes.json()) as any;
    expect(overview.overview.averagePercentage).toBe(90);
    expect(overview.overview.lessonCompletionRate).toBe(50); // 1 of 2 students completed lesson
    expect(overview.topStudents).toHaveLength(1);
    expect(overview.topStudents[0].studentId).toBe('stu_1');

    const hwAnalyticsRes = await handleGetTeacherAnalyticsProxy(homeworkId, teacher, env);
    expect(hwAnalyticsRes.overviewAverage).toBe(90);

    const tableRes = await handleGetTeacherStudentsTable(
      teacher,
      new Request('https://example.test/api/v1/teacher/reports/students-table?page=1&pageSize=10&sortBy=averagePercentage&sortDir=desc'),
      env
    );
    const tableJson = (await tableRes.json()) as any;
    expect(tableJson.totalCount).toBe(2);
    expect(tableJson.rows[0].studentId).toBe('stu_1');
    expect(tableJson.rows[0].gradeTier).toBe('EXCELLENT');
    expect(tableJson.rows[1].studentId).toBe('stu_2');
    expect(tableJson.rows[1].averagePercentage).toBeNull();
    expect(tableJson.rows[1].gradeTier).toBe('INCOMPLETE_EVALUATION');

    // 3. Push token endpoint persists device token honestly reporting remotePushProvisioned: false
    const tokenRes = await handleUpdatePushToken(
      student1,
      new Request('https://example.test/api/v1/devices/push-token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pushToken: 'demo_fcm_token_xyz' }),
      }),
      env
    );
    expect(tokenRes.status).toBe(200);
    const tokenJson = (await tokenRes.json()) as any;
    expect(tokenJson.registered).toBe(true);
    expect(tokenJson.remotePushProvisioned).toBe(false);
    expect(db.devices[0].push_token).toBe('demo_fcm_token_xyz');
  });
});

async function handleGetTeacherAnalyticsProxy(homeworkId: string, t: UserContext, env: Env) {
  const res = await handleGetTeacherHomeworkAnalytics(homeworkId, t, env);
  const data = (await res.json()) as any;
  return { status: res.status, overviewAverage: data.summary?.averagePercentage };
}
