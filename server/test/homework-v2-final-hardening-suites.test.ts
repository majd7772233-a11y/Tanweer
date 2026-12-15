import { beforeEach, describe, expect, it, vi } from 'vitest';
import { Env, UserContext } from '../src/env';
import { hashString } from '../src/lib/crypto';
import { runScheduledCronJobs } from '../src/index';
import { handleGetMedia } from '../src/services/media';
import {
  handleGetMyContentProgress,
  handleOpenLessonPage,
  handleRecordLessonPageView,
  handleRecordStudentContentProgress,
} from '../src/services/lessonProgress';
import {
  ATTEMPT_EXPIRY_GRACE_PERIOD_MS,
  ATTEMPT_EXPIRY_POLICY,
  handleSaveAttemptDraftV2,
  handleStartOrResumeAttemptV2,
  handleSubmitAttemptV2,
} from '../src/services/homeworkV2Student';
import {
  handleCreateHomeworkV2,
  handleCreateOrUpdateDraftVersionV2,
  handlePreviewDraftVersionV2,
  handlePublishDraftVersionV2,
  handlePublishHomeworkV2,
  handleScheduleHomeworkV2,
  publishDueScheduledHomeworks,
} from '../src/services/homeworkV2Teacher';
import {
  clearPushTokenCacheForTests,
  retryPendingPushDeliveries,
  sendPushToUsers,
} from '../src/services/push';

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
  return JSON.stringify({
    type: 'service_account',
    project_id: 'tanweer-b2e3d',
    client_email: 'tanweer-push-test@tanweer-b2e3d.iam.gserviceaccount.com',
    private_key: `-----BEGIN PRIVATE KEY-----\n${lines}\n-----END PRIVATE KEY-----`,
    token_uri: 'https://oauth2.googleapis.com/token',
  });
}

/**
 * Stateful in-memory D1 test double with explicit SQL failure/lock injection hooks
 * for Suites A-F. Uses atomic check-and-set semantics matching SQLite/D1.
 */
class FinalHardeningDb {
  users: Record<string, any> = {
    admin_1: { id: 'admin_1', role: 'ADMIN', status: 'ACTIVE', full_name: 'أ. المدير', phone_number: '7700001', preferred_language: 'ar', notify_homework: 1, notify_exams: 1, notify_schedule: 1 },
    teacher_1: { id: 'teacher_1', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. خالد', phone_number: '7700002', preferred_language: 'ar', notify_homework: 1, notify_exams: 1, notify_schedule: 1 },
    teacher_2: { id: 'teacher_2', role: 'TEACHER', status: 'ACTIVE', full_name: 'أ. طارق', phone_number: '7700003', preferred_language: 'ar', notify_homework: 1, notify_exams: 1, notify_schedule: 1 },
    stu_1: { id: 'stu_1', role: 'STUDENT', status: 'ACTIVE', full_name: 'سعيد محمد', phone_number: '7700005', grade_id: 10, section_id: 'A', preferred_language: 'ar', notify_homework: 1, notify_exams: 1, notify_schedule: 1 },
    stu_2: { id: 'stu_2', role: 'STUDENT', status: 'ACTIVE', full_name: 'عمر علي', phone_number: '7700006', grade_id: 10, section_id: 'A', preferred_language: 'en', notify_homework: 1, notify_exams: 1, notify_schedule: 1 },
  };
  groups: Record<string, any> = {
    g_10a: { id: 'g_10a', name: 'العاشر أ', type: 'CLASS' },
    g_10b: { id: 'g_10b', name: 'العاشر ب', type: 'CLASS' },
  };
  subjects: Record<string, any> = {
    sub_math: { id: 'sub_math', name_ar: 'الرياضيات', icon: '📐', color_hex: '#00E5FF' },
  };
  groupMembers: any[] = [
    { group_id: 'g_10a', user_id: 'teacher_1', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'teacher_2', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_1', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_2', role: 'STUDENT', status: 'ACTIVE' },
  ];
  teacherAssignments: any[] = [
    { id: 'ta_1', teacher_id: 'teacher_1', group_id: 'g_10a', subject_id: 'sub_math' },
    { id: 'ta_2', teacher_id: 'teacher_2', group_id: 'g_10a', subject_id: 'sub_math' },
  ];
  sessions: any[] = [];
  gradingPolicies: any[] = [];
  homeworks: any[] = [];
  homeworkVersions: any[] = [];
  homeworkVersionPreviews: any[] = [];
  homeworkPublishIdempotency: any[] = [];
  homeworkQuestions: any[] = [];
  homeworkOptions: any[] = [];
  homeworkKeys: any[] = [];
  homeworkAttempts: any[] = [];
  homeworkAnswers: any[] = [];
  homeworkProgress: any[] = [];
  homeworkHandwritten: any[] = [];
  notifications: any[] = [];
  devices: any[] = [
    { device_id: 'dev_stu1', user_id: 'stu_1', push_token: 'fcm_tok_stu1', language: 'ar', last_seen: 100 },
    { device_id: 'dev_stu2', user_id: 'stu_2', push_token: 'fcm_tok_stu2', language: 'en', last_seen: 100 },
  ];
  pushDeliveryLog: any[] = [];
  contents: any[] = [
    { id: 'cnt_1', group_id: 'g_10a', status: 'PUBLISHED', views_count: 0 },
    { id: 'cnt_archived', group_id: 'g_10a', status: 'ARCHIVED', views_count: 0 },
  ];
  contentMedia: any[] = [
    { id: 'pg_1', content_id: 'cnt_1', object_key: 'med_pg_1', url: '/api/v1/media/med_pg_1' },
    { id: 'pg_2', content_id: 'cnt_1', object_key: 'med_pg_2', url: '/api/v1/media/med_pg_2' },
    { id: 'pg_arch', content_id: 'cnt_archived', object_key: 'med_pg_arch', url: '/api/v1/media/med_pg_arch' },
  ];
  mediaBlobs: any[] = [
    { id: 'med_pg_1', mime_type: 'image/png', data: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 1, 2, 3, 4]), uploaded_by: 'teacher_1' },
    { id: 'med_pg_2', mime_type: 'image/png', data: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 5, 6, 7, 8]), uploaded_by: 'teacher_1' },
    { id: 'med_pg_arch', mime_type: 'image/png', data: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 9, 9, 9, 9]), uploaded_by: 'teacher_1' },
  ];
  lessonPageViewReceipts: any[] = [];
  studentContentPageViews: any[] = [];
  studentContentProgress: any[] = [];
  cronExecutionLog: any[] = [];

  // Fault injection controls
  failBatchError: Error | null = null;
  failGradingPoliciesQuery = false;
  failPreviewTableMissing = false;
  failPreviewInsertZeroChanges = false;
  failImpactCountQuery = false;
  failIdempotencyQuery = false;
  failReceiptInsertError = false;
  failReceiptVerifyError = false;
  failDeviceQueryError = false;
  onClaimPublishLockHook: (() => Promise<void> | void) | null = null;

  prepare(sql: string) {
    const normalized = sql.replace(/\s+/g, ' ').trim();
    const upper = normalized.toUpperCase();
    let values: unknown[] = [];

    const executeRun = async (): Promise<{ meta: { changes: number } }> => {
      if (upper.startsWith('INSERT INTO HOMEWORKS')) {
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
          scheduled_publish_at: null,
          scheduled_by: null,
          draft_version_id: null,
          publish_lock_token: null,
          publish_lock_expires_at: null,
          publish_failure_reason: null,
          publish_failed_at: null,
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = ?, PUBLISH_LOCK_EXPIRES_AT = ?, UPDATED_AT = ? WHERE ID = ? AND STATUS = ?')) {
        const [token, expAt, updAt, hwId, expectedStatus, nowGuard] = values;
        const hw = this.homeworks.find(
          h =>
            h.id === String(hwId) &&
            h.status === String(expectedStatus) &&
            (h.publish_lock_token == null || Number(h.publish_lock_expires_at || 0) <= Number(nowGuard))
        );
        if (!hw) return { meta: { changes: 0 } };
        hw.publish_lock_token = token;
        hw.publish_lock_expires_at = expAt;
        hw.updated_at = updAt;
        if (this.onClaimPublishLockHook) {
          await this.onClaimPublishLockHook();
        }
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = ?, PUBLISH_LOCK_EXPIRES_AT = ?, UPDATED_AT = ? WHERE ID = ?')) {
        const [token, expAt, updAt, hwId, nowGuard] = values;
        const hw = this.homeworks.find(
          h =>
            h.id === String(hwId) &&
            (h.publish_lock_token == null || Number(h.publish_lock_expires_at || 0) <= Number(nowGuard))
        );
        if (!hw) return { meta: { changes: 0 } };
        hw.publish_lock_token = token;
        hw.publish_lock_expires_at = expAt;
        hw.updated_at = updAt;
        if (this.onClaimPublishLockHook) {
          await this.onClaimPublishLockHook();
        }
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET PUBLISH_LOCK_TOKEN = NULL, PUBLISH_LOCK_EXPIRES_AT = NULL, PUBLISH_FAILURE_REASON = ?')) {
        const [reason, failedAt, updAt, hwId, lockTok] = values;
        const hw = this.homeworks.find(h => h.id === String(hwId) && h.publish_lock_token === lockTok);
        if (!hw) return { meta: { changes: 0 } };
        hw.publish_lock_token = null;
        hw.publish_lock_expires_at = null;
        hw.publish_failure_reason = reason;
        hw.publish_failed_at = failedAt;
        hw.updated_at = updAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET STATUS = \'SCHEDULED\', SCHEDULED_PUBLISH_AT = ?')) {
        const hasTotalPoints = upper.includes('TOTAL_POINTS = ?');
        const schedAt = values[0];
        const schedBy = values[1];
        const totalPoints = hasTotalPoints ? values[2] : undefined;
        const updAt = hasTotalPoints ? values[3] : values[2];
        const hwId = hasTotalPoints ? values[4] : values[3];
        const hw = this.homeworks.find(h => h.id === String(hwId) && ['DRAFT', 'SCHEDULED'].includes(h.status));
        if (!hw) return { meta: { changes: 0 } };
        hw.status = 'SCHEDULED';
        hw.scheduled_publish_at = schedAt;
        hw.scheduled_by = schedBy;
        if (totalPoints !== undefined) hw.total_points = totalPoints;
        hw.updated_at = updAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET TOTAL_POINTS = ?, UPDATED_AT = ? WHERE ID = ?')) {
        const [totalPoints, updAt, hwId] = values;
        const hw = this.homeworks.find(h => h.id === String(hwId));
        if (!hw) return { meta: { changes: 0 } };
        hw.total_points = totalPoints;
        hw.updated_at = updAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET DRAFT_VERSION_ID = ?')) {
        const [dvId, updAt, hwId] = values;
        const hw = this.homeworks.find(h => h.id === String(hwId));
        if (!hw) return { meta: { changes: 0 } };
        hw.draft_version_id = dvId;
        hw.updated_at = updAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORKS SET TITLE = ?, DETAILS = ?, KIND = ?')) {
        const hwId = String(values[values.length - 1]);
        const hw = this.homeworks.find(h => h.id === hwId);
        if (!hw) return { meta: { changes: 0 } };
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
        hw.scheduled_publish_at = null;
        hw.scheduled_by = null;
        hw.publish_lock_token = null;
        hw.publish_lock_expires_at = null;
        hw.publish_failure_reason = null;
        hw.publish_failed_at = null;
        hw.total_points = values[18];
        hw.published_at = hw.published_at ?? values[19];
        hw.published_version_id = values[20];
        hw.draft_version_id = null;
        hw.updated_at = values[21];
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_QUESTIONS')) {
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
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_QUESTIONS SET VERSION_ID = ?')) {
        const [verId, updAt, hwId] = values;
        let changes = 0;
        for (const q of this.homeworkQuestions) {
          if (q.homework_id === String(hwId) && (!q.version_id || q.version_id === '')) {
            q.version_id = verId;
            q.updated_at = updAt;
            changes++;
          }
        }
        return { meta: { changes } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_OPTIONS')) {
        this.homeworkOptions.push({
          id: values[0],
          question_id: values[1],
          option_key: values[2],
          option_text: values[3],
          right_id: values[4],
          right_text: values[5],
          sort_order: values[6],
          media_url: values[7],
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_QUESTION_KEYS')) {
        this.homeworkKeys.push({
          id: values[0],
          question_id: values[1],
          answer_mode: values[2],
          key_json: values[3],
          rubric_points_json: values[4],
          accepted_alternates_json: values[5],
          explanation_text: values[6],
          updated_at: values[7],
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_VERSIONS SET VERSION_STATUS = \'SUPERSEDED\'')) {
        const [updAt, hwId, keepVerId] = values;
        let changes = 0;
        for (const v of this.homeworkVersions) {
          if (v.homework_id === String(hwId) && v.id !== String(keepVerId) && v.version_status === 'PUBLISHED') {
            v.version_status = 'SUPERSEDED';
            v.updated_at = updAt;
            changes++;
          }
        }
        return { meta: { changes } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_VERSIONS SET TITLE = ?') && upper.includes("VERSION_STATUS = 'PUBLISHED'")) {
        const verId = String(values[values.length - 2]);
        const hwId = String(values[values.length - 1]);
        const v = this.homeworkVersions.find(x => x.id === verId && x.homework_id === hwId);
        if (!v) return { meta: { changes: 0 } };
        v.title = values[0];
        v.details = values[1];
        v.kind = values[2];
        v.due_date = values[3];
        v.due_at = values[4];
        v.available_from = values[5];
        v.duration_minutes = values[6];
        v.max_attempts = values[7];
        v.allow_retry = values[8];
        v.allow_late_submission = values[9];
        v.shuffle_questions = values[10];
        v.shuffle_options = values[11];
        v.result_visibility = values[12];
        v.show_correct_answers_after_close = values[13];
        v.allow_resubmission = values[14];
        v.allow_multiple_files = values[15];
        v.total_points = values[16];
        v.media_urls_json = values[17];
        v.grading_policy_id = values[18];
        v.grading_policy_snapshot_json = values[19];
        v.version_status = 'PUBLISHED';
        v.publish_reason = values[20];
        v.published_by = values[21];
        v.published_at = values[22];
        v.snapshot_json = values[23];
        v.updated_at = values[24];
        v.snapshot_completeness = 'COMPLETE';
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_VERSIONS SET TITLE = ?') && upper.includes('WHERE ID = ?')) {
        const verId = String(values[values.length - 1]);
        const v = this.homeworkVersions.find(x => x.id === verId);
        if (!v) return { meta: { changes: 0 } };
        v.title = values[0];
        v.total_points = values[16];
        v.snapshot_json = values[21];
        v.updated_at = values[22];
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_VERSIONS')) {
        const isDraft = upper.includes("'DRAFT'");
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
          published_at: isDraft ? null : values[25],
          media_urls_json: isDraft ? values[25] : values[26],
          grading_policy_id: isDraft ? values[26] : values[27],
          grading_policy_snapshot_json: isDraft ? values[27] : values[28],
          version_status: isDraft ? 'DRAFT' : 'PUBLISHED',
          publish_reason: isDraft ? values[28] : values[29],
          published_by: isDraft ? null : values[30],
          updated_at: isDraft ? values[29] : values[31],
          snapshot_completeness: 'COMPLETE',
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_VERSION_PREVIEWS')) {
        if (this.failPreviewTableMissing) {
          throw new Error('no such table: homework_version_previews');
        }
        if (this.failPreviewInsertZeroChanges) {
          return { meta: { changes: 0 } };
        }
        const [hwId, verId, draftHash, previewToken, previewedBy, previewedAt, expiresAt] = values;
        const idx = this.homeworkVersionPreviews.findIndex(
          p => p.homework_id === hwId && p.version_id === verId && p.draft_hash === draftHash
        );
        const rec = {
          homework_id: hwId,
          version_id: verId,
          draft_hash: draftHash,
          preview_token: previewToken,
          previewed_by: previewedBy,
          previewed_at: previewedAt,
          expires_at: expiresAt,
        };
        if (idx >= 0) this.homeworkVersionPreviews[idx] = rec;
        else this.homeworkVersionPreviews.push(rec);
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT OR IGNORE INTO HOMEWORK_PUBLISH_IDEMPOTENCY')) {
        if (this.failIdempotencyQuery) throw new Error('D1 idempotency write unavailable');
        const isCompleted = upper.includes("'COMPLETED'");
        const hwId = values[0];
        const verId = values[1];
        const key = values[2];
        const exists = this.homeworkPublishIdempotency.some(
          r => r.homework_id === hwId && r.version_id === verId && r.idempotency_key === key
        );
        if (exists) return { meta: { changes: 0 } };
        this.homeworkPublishIdempotency.push({
          homework_id: hwId,
          version_id: verId,
          idempotency_key: key,
          response_json: isCompleted ? values[3] : '{}',
          status: isCompleted ? 'COMPLETED' : 'PROCESSING',
          created_at: isCompleted ? values[4] : values[3],
          updated_at: isCompleted ? values[5] : values[4],
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_PUBLISH_IDEMPOTENCY SET UPDATED_AT = ?')) {
        if (this.failIdempotencyQuery) throw new Error('D1 idempotency takeover unavailable');
        const [nowTs, hwId, verId, key, staleBefore] = values;
        const row = this.homeworkPublishIdempotency.find(
          r =>
            r.homework_id === hwId &&
            r.version_id === verId &&
            r.idempotency_key === key &&
            r.status === 'PROCESSING' &&
            Number(r.updated_at ?? r.created_at ?? 0) <= Number(staleBefore)
        );
        if (!row) return { meta: { changes: 0 } };
        row.updated_at = nowTs;
        row.response_json = '{}';
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_PUBLISH_IDEMPOTENCY SET RESPONSE_JSON = ?')) {
        if (this.failIdempotencyQuery) throw new Error('D1 idempotency finalize unavailable');
        const [respJson, updAt, hwId, verId, key] = values;
        const row = this.homeworkPublishIdempotency.find(
          r => r.homework_id === hwId && r.version_id === verId && r.idempotency_key === key
        );
        if (!row) return { meta: { changes: 0 } };
        row.response_json = respJson;
        row.status = 'COMPLETED';
        row.updated_at = updAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('DELETE FROM HOMEWORK_PUBLISH_IDEMPOTENCY')) {
        const [hwId, verId, key] = values;
        const before = this.homeworkPublishIdempotency.length;
        this.homeworkPublishIdempotency = this.homeworkPublishIdempotency.filter(
          r => !(r.homework_id === hwId && r.version_id === verId && r.idempotency_key === key && r.status === 'PROCESSING')
        );
        return { meta: { changes: before - this.homeworkPublishIdempotency.length } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_ATTEMPTS')) {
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
          submitted_at: null,
          is_late: 0,
          auto_score: null,
          final_score: null,
          percentage: null,
          review_status: 'NOT_REQUIRED',
          grading_status: 'PENDING',
          idempotency_key: null,
          created_at: values[11],
          updated_at: values[12],
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_ATTEMPTS SET LAST_SAVED_AT = ?')) {
        const att = this.homeworkAttempts.find(a => a.id === String(values[2]));
        if (att) {
          att.last_saved_at = values[0];
          att.updated_at = values[1];
        }
        return { meta: { changes: att ? 1 : 0 } };
      }

      if (upper.startsWith('UPDATE HOMEWORK_ATTEMPTS SET STATUS = ?')) {
        const att = this.homeworkAttempts.find(a => a.id === String(values[11]) && a.status === 'IN_PROGRESS');
        if (!att) return { meta: { changes: 0 } };
        att.status = values[0];
        att.submitted_at = values[1];
        att.is_late = values[2];
        att.auto_score = values[3];
        att.final_score = values[4];
        att.max_score = values[5];
        att.percentage = values[6];
        att.review_status = values[7];
        att.grading_status = values[8];
        if (values[9] != null) att.idempotency_key = values[9];
        att.updated_at = values[10];
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_ANSWERS')) {
        const isDraftSave = values.length === 9;
        const attId = String(values[1]);
        const qId = String(values[2]);
        const idx = this.homeworkAnswers.findIndex(a => a.attempt_id === attId && a.question_id === qId);
        if (isDraftSave) {
          const row = {
            id: values[0],
            attempt_id: attId,
            question_id: qId,
            question_type: values[3],
            original_answer_text: values[4],
            selected_ids_json: values[5],
            answer_payload_json: values[6],
            max_score: values[7],
            updated_at: values[8],
          };
          if (idx >= 0) this.homeworkAnswers[idx] = { ...this.homeworkAnswers[idx], ...row };
          else this.homeworkAnswers.push(row);
        } else {
          const row = {
            id: values[0],
            attempt_id: attId,
            question_id: qId,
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
          if (idx >= 0) this.homeworkAnswers[idx] = { ...this.homeworkAnswers[idx], ...row };
          else this.homeworkAnswers.push(row);
        }
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO HOMEWORK_STUDENT_PROGRESS')) {
        const hwId = String(values[0]);
        const stuId = String(values[1]);
        const idx = this.homeworkProgress.findIndex(p => p.homework_id === hwId && p.student_id === stuId);
        const isAttemptStart = values.length === 10;
        const row = isAttemptStart
          ? {
              homework_id: hwId,
              student_id: stuId,
              group_id: values[2],
              status: 'IN_PROGRESS',
              opened_at: values[3],
              first_started_at: values[4],
              last_activity_at: values[5],
              max_score: values[6],
              attempts_used: values[7],
              current_attempt_id: values[8],
              updated_at: values[9],
            }
          : {
              homework_id: hwId,
              student_id: stuId,
              group_id: values[2],
              status: values[3],
              opened_at: values[4],
              first_started_at: values[5],
              last_activity_at: values[6],
              submitted_at: values[7],
              approved_at: values[8],
              approved_score: values[9],
              max_score: values[10],
              approved_percentage: values[11],
              is_late: values[12],
              attempts_used: values[13],
              review_status: values[14],
              current_attempt_id: values[15],
              updated_at: values[16],
            };
        if (idx >= 0) this.homeworkProgress[idx] = { ...this.homeworkProgress[idx], ...row };
        else this.homeworkProgress.push(row);
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO LESSON_PAGE_VIEW_RECEIPTS')) {
        if (this.failReceiptInsertError) throw new Error('D1 insert lesson_page_view_receipts failed');
        this.lessonPageViewReceipts.push({
          receipt_id: values[0],
          content_id: values[1],
          page_id: values[2],
          student_id: values[3],
          token_hash: values[4],
          issued_at: values[5],
          expires_at: values[6],
          consumed_at: null,
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE LESSON_PAGE_VIEW_RECEIPTS SET CONSUMED_AT = ?')) {
        const [consumedAt, rid, cid, pid, sid] = values;
        const row = this.lessonPageViewReceipts.find(
          r =>
            r.receipt_id === String(rid) &&
            r.content_id === String(cid) &&
            r.page_id === String(pid) &&
            r.student_id === String(sid) &&
            r.consumed_at == null
        );
        if (!row) return { meta: { changes: 0 } };
        row.consumed_at = consumedAt;
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO STUDENT_CONTENT_PAGE_VIEWS')) {
        const [cid, sid, pid, gid, fvt, lvt, rid, pv] = values;
        const idx = this.studentContentPageViews.findIndex(
          v => v.content_id === cid && v.student_id === sid && v.page_id === pid
        );
        if (idx >= 0) {
          this.studentContentPageViews[idx] = {
            ...this.studentContentPageViews[idx],
            last_viewed_at: lvt,
            view_count: Number(this.studentContentPageViews[idx].view_count || 1) + 1,
            receipt_id: rid,
            proof_version: pv,
          };
        } else {
          this.studentContentPageViews.push({
            content_id: cid,
            student_id: sid,
            page_id: pid,
            group_id: gid,
            first_viewed_at: fvt,
            last_viewed_at: lvt,
            view_count: 1,
            receipt_id: rid,
            proof_version: pv,
          });
        }
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO STUDENT_CONTENT_PROGRESS')) {
        const [cid, sid, gid, fvt, lvt, pct, vpc, tpc, isComp, compAt, compMethod, stage, policy, lastPg, updAt] = values;
        const idx = this.studentContentProgress.findIndex(p => p.content_id === cid && p.student_id === sid);
        const rec = {
          content_id: cid,
          student_id: sid,
          group_id: gid,
          first_viewed_at: fvt,
          last_viewed_at: lvt,
          progress_percent: pct,
          viewed_pages_count: vpc,
          total_pages_count: tpc,
          is_completed: isComp,
          completed_at: compAt,
          completion_method: compMethod,
          progress_stage: stage,
          completion_policy: policy,
          last_verified_page_id: lastPg,
          updated_at: updAt,
        };
        if (idx >= 0) this.studentContentProgress[idx] = rec;
        else this.studentContentProgress.push(rec);
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE CONTENTS SET VIEWS_COUNT')) {
        const c = this.contents.find(x => x.id === String(values[0]));
        if (c) c.views_count = Number(c.views_count || 0) + 1;
        return { meta: { changes: c ? 1 : 0 } };
      }

      if (upper.startsWith('INSERT INTO USER_NOTIFICATIONS')) {
        this.notifications.push({
          id: values[0],
          user_id: values[1],
          type: values[2],
          title: values[3],
          body: values[4],
          related_id: values[5],
          group_id: values[6],
          created_at: values[7],
          title_en: values[8] ?? null,
          body_en: values[9] ?? null,
        });
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('INSERT INTO PUSH_DELIVERY_LOG')) {
        const idx = this.pushDeliveryLog.findIndex(p => p.id === values[0]);
        const rec = {
          id: values[0],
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
          created_at: values[11],
          updated_at: values[12],
        };
        if (idx >= 0) this.pushDeliveryLog[idx] = rec;
        else this.pushDeliveryLog.push(rec);
        return { meta: { changes: 1 } };
      }

      if (upper.startsWith('UPDATE DEVICES SET PUSH_TOKEN = NULL')) {
        const [uid, did, tok] = values.map(String);
        const d = this.devices.find(x => x.user_id === uid && x.device_id === did && x.push_token === tok);
        if (d) d.push_token = null;
        return { meta: { changes: d ? 1 : 0 } };
      }

      if (upper.startsWith('INSERT INTO CRON_EXECUTION_LOG')) {
        this.cronExecutionLog.push({
          id: values[0],
          job_name: values[1],
          status: values[2],
          details_json: values[3],
          error_message: values[4],
          executed_at: values[5],
        });
        return { meta: { changes: 1 } };
      }

      return { meta: { changes: 1 } };
    };

    const stmt: any = {
      bind: (...args: unknown[]) => {
        values = args;
        return stmt;
      },
      first: async <T = any>(): Promise<T | null> => {
        if (upper.includes('FROM SESSIONS S JOIN USERS U')) {
          const [tokenHash, nowTs] = values;
          const s = this.sessions.find(x => x.refresh_token_hash === tokenHash && Number(x.expires_at) > Number(nowTs));
          if (!s) return null;
          const u = this.users[s.user_id];
          if (!u) return null;
          return {
            id: s.id,
            user_id: s.user_id,
            device_id: s.device_id,
            expires_at: s.expires_at,
            phone_number: u.phone_number,
            full_name: u.full_name,
            grade_id: u.grade_id,
            section_id: u.section_id,
            role: u.role,
            status: u.status,
          } as T;
        }
        if (upper.includes('FROM USERS WHERE ID = ?')) {
          return (this.users[String(values[0])] || null) as T | null;
        }
        if (upper.includes('FROM GROUPS WHERE ID = ?')) {
          return (this.groups[String(values[0])] || null) as T | null;
        }
        if (upper.includes('FROM SUBJECTS WHERE')) {
          const target = String(values[0]).toLowerCase();
          return (Object.values(this.subjects).find(s => s.id.toLowerCase() === target) || null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE GROUP_ID = ? AND USER_ID = ?')) {
          const [gid, uid] = values.map(String);
          const m = this.groupMembers.find(
            x => x.group_id === gid && x.user_id === uid && (!upper.includes("STATUS = 'ACTIVE'") || x.status === 'ACTIVE')
          );
          return (m ? { ...m } : null) as T | null;
        }
        if (upper.includes('FROM GROUP_MEMBERS WHERE USER_ID = ? AND GROUP_ID = ?')) {
          const [uid, gid] = values.map(String);
          const m = this.groupMembers.find(
            x => x.group_id === gid && x.user_id === uid && x.status === 'ACTIVE'
          );
          return (m ? { ok: 1 } : null) as T | null;
        }
        if (upper.includes('FROM TEACHER_ASSIGNMENTS WHERE TEACHER_ID = ? AND GROUP_ID = ?')) {
          const [tid, gid, sub, canon] = values.map(String);
          const found = this.teacherAssignments.find(
            a => a.teacher_id === tid && a.group_id === gid && (a.subject_id === sub || a.subject_id.replace(/^sub_/, '') === canon)
          );
          return (found ? { id: found.id } : null) as T | null;
        }
        if (upper.includes('FROM GRADING_POLICIES')) {
          if (this.failGradingPoliciesQuery) throw new Error('D1 grading policies unavailable');
          return (this.gradingPolicies[0] || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORKS WHERE ID = ?')) {
          return (this.homeworks.find(h => h.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ? AND HOMEWORK_ID = ? AND VERSION_STATUS = \'DRAFT\'')) {
          return (this.homeworkVersions.find(v => v.id === values[0] && v.homework_id === values[1] && v.version_status === 'DRAFT') || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_VERSIONS WHERE ID = ?')) {
          return (this.homeworkVersions.find(v => v.id === String(values[0])) || null) as T | null;
        }
        if (upper.includes('SELECT COALESCE(MAX(VERSION_NUMBER), 0) AS MAX_VER FROM HOMEWORK_VERSIONS')) {
          const max = this.homeworkVersions
            .filter(v => v.homework_id === String(values[0]))
            .reduce((m, v) => Math.max(m, Number(v.version_number || 0)), 0);
          return { max_ver: max } as T;
        }
        if (upper.includes('FROM HOMEWORK_VERSION_PREVIEWS WHERE HOMEWORK_ID = ?')) {
          if (this.failPreviewTableMissing) throw new Error('no such table: homework_version_previews');
          const [hwId, verId, draftHash, previewedBy, nowTs] = values;
          return (this.homeworkVersionPreviews.find(
            p =>
              p.homework_id === hwId &&
              p.version_id === verId &&
              p.draft_hash === draftHash &&
              p.previewed_by === previewedBy &&
              Number(p.expires_at) > Number(nowTs)
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_PUBLISH_IDEMPOTENCY WHERE HOMEWORK_ID = ?')) {
          if (this.failIdempotencyQuery) throw new Error('D1 idempotency read unavailable');
          const [hwId, verId, key] = values;
          return (this.homeworkPublishIdempotency.find(
            r => r.homework_id === hwId && r.version_id === verId && r.idempotency_key === key
          ) || null) as T | null;
        }
        if (upper.includes('SELECT (SELECT COUNT(*) FROM HOMEWORK_ATTEMPTS') && upper.includes('AS TOTAL')) {
          if (this.failImpactCountQuery) throw new Error('D1 student impact count query failed');
          const hwId = String(values[0]);
          const cnt =
            this.homeworkAttempts.filter(a => a.homework_id === hwId).length +
            this.homeworkHandwritten.filter(s => s.homework_id === hwId).length;
          return { total: cnt } as T;
        }
        if (upper.includes('AS ATTEMPTS_COUNT') && upper.includes('AS IN_PROGRESS_COUNT')) {
          if (this.failImpactCountQuery) throw new Error('D1 preview impact query failed');
          const hwId = String(values[0]);
          const atts = this.homeworkAttempts.filter(a => a.homework_id === hwId);
          const subs = this.homeworkHandwritten.filter(s => s.homework_id === hwId);
          const distinctStudents = new Set([...atts.map(a => a.student_id), ...subs.map(s => s.student_id)]);
          return {
            attempts_count: atts.length,
            in_progress_count: atts.filter(a => a.status === 'IN_PROGRESS').length,
            submissions_count: subs.length,
            active_students_count: distinctStudents.size,
          } as T;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE ID = ? AND HOMEWORK_ID = ? AND STUDENT_ID = ? AND IDEMPOTENCY_KEY = ?')) {
          return (this.homeworkAttempts.find(
            a => a.id === values[0] && a.homework_id === values[1] && a.student_id === values[2] && a.idempotency_key === values[3]
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE HOMEWORK_ID = ? AND STUDENT_ID = ? AND STATUS =')) {
          return (this.homeworkAttempts.find(
            a => a.homework_id === values[0] && a.student_id === values[1] && a.status === 'IN_PROGRESS'
          ) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_ATTEMPTS WHERE ID = ? AND HOMEWORK_ID = ? AND STUDENT_ID = ?')) {
          return (this.homeworkAttempts.find(
            a => a.id === values[0] && a.homework_id === values[1] && a.student_id === values[2]
          ) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM HOMEWORK_QUESTIONS WHERE HOMEWORK_ID = ?')) {
          return { cnt: this.homeworkQuestions.filter(q => q.homework_id === values[0]).length } as T;
        }
        if (upper.startsWith('SELECT ID, QUESTION_TYPE, POINTS FROM HOMEWORK_QUESTIONS WHERE ID = ?')) {
          return (this.homeworkQuestions.find(q => q.id === values[0] && q.homework_id === values[1]) || null) as T | null;
        }
        if (upper.includes('FROM HOMEWORK_QUESTION_KEYS WHERE QUESTION_ID = ?')) {
          return (this.homeworkKeys.find(k => k.question_id === values[0]) || null) as T | null;
        }
        if (upper.includes('FROM MEDIA_BLOBS WHERE ID = ?')) {
          return (this.mediaBlobs.find(m => m.id === values[0]) || null) as T | null;
        }
        if (upper.includes('FROM CONTENTS WHERE ID = ?')) {
          return (this.contents.find(c => c.id === values[0]) || null) as T | null;
        }
        if (upper.startsWith('SELECT COUNT(*) AS CNT FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          return { cnt: this.contentMedia.filter(m => m.content_id === values[0]).length } as T;
        }
        if (upper.startsWith('SELECT ID FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const [cid, p1, p2] = values;
          const row = this.contentMedia.find(m => m.content_id === cid && (m.id === p1 || m.object_key === p2));
          return (row ? { id: row.id } : null) as T | null;
        }
        if (upper.includes('FROM LESSON_PAGE_VIEW_RECEIPTS WHERE RECEIPT_ID = ?')) {
          if (this.failReceiptVerifyError) throw new Error('D1 verify receipt failed');
          const [rid, cid, pid, sid] = values;
          return (this.lessonPageViewReceipts.find(
            r => r.receipt_id === rid && r.content_id === cid && r.page_id === pid && r.student_id === sid
          ) || null) as T | null;
        }
        if (upper.startsWith('SELECT FIRST_VIEWED_AT, LAST_VERIFIED_PAGE_ID')) {
          return (this.studentContentProgress.find(p => p.content_id === values[0] && p.student_id === values[1]) || null) as T | null;
        }
        return null;
      },
      all: async <T = any>(): Promise<{ results: T[] }> => {
        if (upper.includes('FROM HOMEWORKS WHERE STATUS = \'SCHEDULED\'')) {
          const [now1, now2] = values;
          return {
            results: this.homeworks.filter(
              h =>
                h.status === 'SCHEDULED' &&
                h.scheduled_publish_at != null &&
                Number(h.scheduled_publish_at) <= Number(now1) &&
                (h.publish_lock_token == null || Number(h.publish_lock_expires_at || 0) <= Number(now2))
            ) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTIONS WHERE HOMEWORK_ID = ?')) {
          const hwId = values[0];
          const vId = values.length > 1 ? values[1] : null;
          return {
            results: this.homeworkQuestions.filter(q => q.homework_id === hwId && (!vId || q.version_id === vId)) as T[],
          };
        }
        if (upper.includes('FROM HOMEWORK_QUESTION_OPTIONS WHERE QUESTION_ID = ?')) {
          return { results: this.homeworkOptions.filter(o => o.question_id === values[0]) as T[] };
        }
        if (upper.includes('SELECT ATTEMPT_NUMBER, STATUS FROM HOMEWORK_ATTEMPTS')) {
          return {
            results: this.homeworkAttempts
              .filter(a => a.homework_id === values[0] && a.student_id === values[1])
              .sort((a, b) => Number(b.attempt_number) - Number(a.attempt_number)) as T[],
          };
        }
        if (upper.includes('SELECT QUESTION_ID, ANSWER_PAYLOAD_JSON FROM HOMEWORK_ANSWERS')) {
          return { results: this.homeworkAnswers.filter(a => a.attempt_id === values[0]) as T[] };
        }
        if (upper.includes('SELECT QUESTION_ID, ORIGINAL_ANSWER_TEXT, SELECTED_IDS_JSON, ANSWER_PAYLOAD_JSON FROM HOMEWORK_ANSWERS')) {
          return { results: this.homeworkAnswers.filter(a => a.attempt_id === values[0]) as T[] };
        }
        if (upper.includes('FROM GROUP_MEMBERS GM JOIN USERS U ON U.ID = GM.USER_ID')) {
          const gid = String(values[0]);
          return {
            results: this.groupMembers
              .filter(
                m =>
                  m.group_id === gid &&
                  m.status === 'ACTIVE' &&
                  this.users[m.user_id]?.status === 'ACTIVE' &&
                  this.users[m.user_id]?.role === 'STUDENT'
              )
              .map(m => ({ user_id: m.user_id })) as T[],
          };
        }
        if (upper.includes('FROM CONTENT_MEDIA CM JOIN CONTENTS C')) {
          if (upper.includes('WHERE CM.ID = ? OR CM.OBJECT_KEY = ?')) {
            const needle = String(values[0]);
            return {
              results: this.contentMedia
                .filter(m => m.id === needle || m.object_key === needle || (m.url && m.url.includes(needle)))
                .map(m => {
                  const c = this.contents.find(x => x.id === m.content_id);
                  return {
                    page_id: m.id,
                    content_id: m.content_id,
                    object_key: m.object_key,
                    url: m.url,
                    group_id: c?.group_id || 'g_10a',
                    status: c?.status || 'PUBLISHED',
                  };
                }) as T[],
            };
          }
          const needle = String(values[1]);
          return {
            results: this.contentMedia
              .filter(m => m.id === needle || m.object_key === needle || (m.url && m.url.includes(needle)))
              .map(m => ({
                group_id: this.contents.find(x => x.id === m.content_id)?.group_id || 'g_10a',
                id: m.id,
                url: m.url,
                object_key: m.object_key,
              })) as T[],
          };
        }
        if (upper.includes('SELECT ID FROM CONTENT_MEDIA WHERE CONTENT_ID = ?')) {
          const cid = String(values[0]);
          const targets = new Set(values.slice(1).map(String));
          return {
            results: this.contentMedia
              .filter(m => m.content_id === cid && (targets.has(m.id) || targets.has(m.object_key)))
              .map(m => ({ id: m.id })) as T[],
          };
        }
        if (upper.includes('FROM STUDENT_CONTENT_PROGRESS P WHERE P.GROUP_ID = ?')) {
          return {
            results: this.studentContentProgress.filter(
              p => p.group_id === values[0] && p.student_id === values[1]
            ) as T[],
          };
        }
        if (upper.includes('FROM STUDENT_CONTENT_PAGE_VIEWS SPV JOIN CONTENT_MEDIA CM')) {
          const proofMin = Number(values[values.length - 1]);
          if (upper.includes('WHERE SPV.GROUP_ID = ?')) {
            const [gid, sid] = values;
            return {
              results: this.studentContentPageViews
                .filter(
                  v =>
                    v.group_id === gid &&
                    v.student_id === sid &&
                    this.contentMedia.some(cm => cm.content_id === v.content_id && cm.id === v.page_id) &&
                    Number(v.proof_version || 0) >= proofMin &&
                    Boolean(v.receipt_id)
                )
                .map(v => ({ content_id: v.content_id, page_id: v.page_id })) as T[],
            };
          }
          const [cid, sid] = values;
          return {
            results: this.studentContentPageViews
              .filter(
                v =>
                  v.content_id === cid &&
                  v.student_id === sid &&
                  this.contentMedia.some(cm => cm.content_id === cid && cm.id === v.page_id) &&
                  Number(v.proof_version || 0) >= proofMin &&
                  Boolean(v.receipt_id)
              )
              .map(v => ({ page_id: v.page_id })) as T[],
          };
        }
        if (upper.includes('FROM DEVICES D JOIN USERS U')) {
          if (this.failDeviceQueryError) throw new Error('D1 devices query timeout');
          if (upper.includes('JOIN GROUP_MEMBERS GM')) {
            const gid = String(values[0]);
            const uids = new Set(values.slice(1).map(String));
            const prefCol = upper.includes('NOTIFY_EXAMS')
              ? 'notify_exams'
              : upper.includes('NOTIFY_SCHEDULE')
                ? 'notify_schedule'
                : 'notify_homework';
            return {
              results: this.devices
                .filter(d => {
                  const u = this.users[d.user_id];
                  const activeMem = this.groupMembers.some(
                    gm => gm.group_id === gid && gm.user_id === d.user_id && gm.status === 'ACTIVE'
                  );
                  return (
                    uids.has(d.user_id) &&
                    u &&
                    u.status === 'ACTIVE' &&
                    Number(u[prefCol] ?? 1) === 1 &&
                    activeMem &&
                    d.push_token &&
                    d.push_token.trim() !== ''
                  );
                })
                .map(d => ({
                  device_id: d.device_id,
                  user_id: d.user_id,
                  push_token: d.push_token,
                  effective_lang: d.language || this.users[d.user_id]?.preferred_language || 'ar',
                })) as T[],
            };
          }
          const uid = String(values[0]);
          return {
            results: this.devices
              .filter(d => d.user_id === uid && d.push_token && d.push_token.trim() !== '')
              .map(d => ({
                device_id: d.device_id,
                push_token: d.push_token,
                effective_lang: d.language || this.users[uid]?.preferred_language || 'ar',
              })) as T[],
          };
        }
        if (upper.includes('FROM PUSH_DELIVERY_LOG P JOIN USER_NOTIFICATIONS N')) {
          const nowTs = Number(values[0]);
          const limit = Number(values[1] ?? 25);
          const rows = this.pushDeliveryLog
            .filter(
              p =>
                p.status === 'RETRY_SCHEDULED' &&
                Number(p.attempts || 1) < 5 &&
                (p.next_retry_at == null || Number(p.next_retry_at) <= nowTs)
            )
            .slice(0, limit)
            .map(p => {
              const n = this.notifications.find(x => x.id === p.notification_id);
              const u = this.users[p.user_id];
              if (!n || !u) return null;
              const d = p.device_id
                ? this.devices.find(x => x.device_id === p.device_id && x.user_id === p.user_id)
                : null;
              return {
                id: p.id,
                notification_id: p.notification_id,
                user_id: p.user_id,
                device_id: p.device_id,
                event_type: p.event_type,
                attempts: p.attempts,
                title: n.title,
                body: n.body,
                title_en: n.title_en,
                body_en: n.body_en,
                homework_id: n.related_id,
                group_id: n.group_id,
                push_token: d?.push_token ?? null,
                user_status: u.status,
                notify_homework: u.notify_homework,
                notify_exams: u.notify_exams,
                notify_schedule: u.notify_schedule,
                effective_lang: d?.language || u.preferred_language || 'ar',
              };
            })
            .filter(Boolean);
          return { results: rows as T[] };
        }
        return { results: [] };
      },
      run: async () => executeRun(),
      _exec: executeRun,
    };
    return stmt;
  }

  async batch(stmts: any[]): Promise<any[]> {
    if (this.failBatchError) throw this.failBatchError;
    const out = [];
    for (const s of stmts) out.push(await s._exec());
    return out;
  }
}

const teacher1: UserContext = {
  userId: 'teacher_1',
  phoneNumber: '7700002',
  fullName: 'أ. خالد',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
  deviceId: 'dev_t1',
  defaultGroupId: 'g_10a',
};

const teacher2: UserContext = {
  userId: 'teacher_2',
  phoneNumber: '7700003',
  fullName: 'أ. طارق',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
  deviceId: 'dev_t2',
  defaultGroupId: 'g_10a',
};

const student1: UserContext = {
  userId: 'stu_1',
  phoneNumber: '7700005',
  fullName: 'سعيد محمد',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
  deviceId: 'dev_stu1',
  defaultGroupId: 'g_10a',
};

function makeEnv(db: FinalHardeningDb, extra: Partial<Env> = {}): Env {
  return {
    DB: db as unknown as D1Database,
    CHAT: {} as any,
    PASSWORD_PEPPER: 'test_pepper',
    SESSION_PEPPER: 'test_session_pepper',
    LESSON_PROGRESS_RECEIPT_SECRET: 'test_lesson_receipt_secret_32bytes_min',
    ENVIRONMENT: 'production',
    ...extra,
  };
}

async function seedPublishedQuizHomework(db: FinalHardeningDb, env: Env, overrides: Record<string, unknown> = {}) {
  const createRes = await handleCreateHomeworkV2(
    teacher1,
    new Request('https://tanweer.test/api/v2/teacher/homeworks', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        groupId: 'g_10a',
        subjectId: 'sub_math',
        title: 'اختبار زمني نهائي',
        dueDate: '2026-12-31',
        kind: 'INTERACTIVE',
        durationMinutes: 10,
        maxAttempts: 2,
        resultVisibility: 'IMMEDIATE',
        status: 'PUBLISHED',
        questions: [
          {
            questionType: 'MCQ',
            promptText: 'كم يساوي 5 + 5؟',
            points: 10,
            options: [
              { optionKey: 'a', optionText: '9', isCorrect: false },
              { optionKey: 'b', optionText: '10', isCorrect: true },
            ],
          },
        ],
        ...overrides,
      }),
    }),
    env
  );
  expect(createRes.status).toBe(201);
  return (await createRes.json()) as any;
}

describe('Homework V2 Final Hardening Verification Suites A-F', () => {
  beforeEach(() => {
    clearPushTokenCacheForTests();
    vi.restoreAllMocks();
  });

  // =========================================================================
  // Suite A: Attempt Expiration
  // =========================================================================
  describe('Suite A — Attempt Expiration', () => {
    it('rejects post-expiry submission, reports grace metadata, blocks late answers from grading, and auto-finalizes saved server draft', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const created = await seedPublishedQuizHomework(db, env);
      const hwId = created.homeworkId as string;

      const startRes = await handleStartOrResumeAttemptV2(hwId, student1, env);
      const startJson = (await startRes.json()) as any;
      const attemptId = startJson.attempt.id as string;
      const q = startJson.questions[0];
      const wrongOpt = q.options.find((o: any) => o.optionKey === 'a');
      const rightOpt = q.options.find((o: any) => o.optionKey === 'b');

      // Save a wrong answer in server draft while still in time
      const draftRes = await handleSaveAttemptDraftV2(
        hwId,
        attemptId,
        student1,
        new Request('https://tanweer.test/draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ answers: [{ questionId: q.id, payload: { selectedIds: [wrongOpt.id] } }] }),
        }),
        env
      );
      expect(draftRes.status).toBe(200);

      // Expire attempt 5s ago (within 15s grace window metadata, strict cutoff still enforced)
      const now = Date.now();
      const att = db.homeworkAttempts.find(a => a.id === attemptId);
      att.expires_at = now - 5_000;

      // Late submit arrives carrying the CORRECT answer — must NOT enter grading!
      const lateSubmit = await handleSubmitAttemptV2(
        hwId,
        attemptId,
        student1,
        new Request('https://tanweer.test/submit', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            idempotencyKey: 'late_submit_1',
            answers: [{ questionId: q.id, payload: { selectedIds: [rightOpt.id] } }],
          }),
        }),
        env
      );
      expect(lateSubmit.status).toBe(409);
      const lateJson = (await lateSubmit.json()) as any;
      expect(lateJson.error.code).toBe('ATTEMPT_EXPIRED');
      expect(lateJson.expired).toBe(true);
      expect(lateJson.withinGraceWindow).toBe(true);
      expect(lateJson.gracePeriodMs).toBe(ATTEMPT_EXPIRY_GRACE_PERIOD_MS);
      expect(lateJson.expiryPolicy).toBe(ATTEMPT_EXPIRY_POLICY);
      expect(lateJson.finalizedAttempt.submittedAt).toBe(att.expires_at);

      // Verify auto-finalized score reflects saved draft (0 pts), NOT the late correct answer (10 pts)
      expect(att.status).toBe('GRADED');
      expect(att.auto_score).toBe(0);
      expect(att.submitted_at).toBe(att.expires_at);
    });

    it('marks withinGraceWindow=false past grace period and handles concurrent submit/expiry atomically', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const created = await seedPublishedQuizHomework(db, env);
      const hwId = created.homeworkId as string;

      const startRes = await handleStartOrResumeAttemptV2(hwId, student1, env);
      const startJson = (await startRes.json()) as any;
      const attemptId = startJson.attempt.id as string;
      const q = startJson.questions[0];
      const rightOpt = q.options.find((o: any) => o.optionKey === 'b');

      // Save right draft before expiry
      await handleSaveAttemptDraftV2(
        hwId,
        attemptId,
        student1,
        new Request('https://tanweer.test/draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ answers: [{ questionId: q.id, payload: { selectedIds: [rightOpt.id] } }] }),
        }),
        env
      );

      // Force expiration well outside grace period (> 15s)
      const att = db.homeworkAttempts.find(a => a.id === attemptId);
      att.expires_at = Date.now() - ATTEMPT_EXPIRY_GRACE_PERIOD_MS - 10_000;

      // Race resume-auto-finalize vs late submit concurrently
      const [resumeRes, submitRes] = await Promise.all([
        handleStartOrResumeAttemptV2(hwId, student1, env),
        handleSubmitAttemptV2(
          hwId,
          attemptId,
          student1,
          new Request('https://tanweer.test/submit', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ answers: [] }),
          }),
          env
        ),
      ]);

      const statuses = [resumeRes.status, submitRes.status].sort();
      // Resume finalized first (403 ATTEMPT_EXPIRED) and concurrent submit returned 409 ATTEMPT_ALREADY_FINALIZED (or vice-versa)
      expect([403, 409]).toContain(statuses[0]);
      expect(statuses[1]).toBe(409);
      expect(att.status).toBe('GRADED');
      expect(att.auto_score).toBe(10);

      // Explicit single check past grace window reports withinGraceWindow = false
      const att2Res = await handleStartOrResumeAttemptV2(hwId, student1, env);
      const att2Json = (await att2Res.json()) as any;
      const att2 = db.homeworkAttempts.find(a => a.id === att2Json.attempt.id);
      att2.expires_at = Date.now() - ATTEMPT_EXPIRY_GRACE_PERIOD_MS - 20_000;

      const pastGraceSubmit = await handleSubmitAttemptV2(
        hwId,
        att2.id,
        student1,
        new Request('https://tanweer.test/submit', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ answers: [] }),
        }),
        env
      );
      const pastGraceJson = (await pastGraceSubmit.json()) as any;
      expect(pastGraceSubmit.status).toBe(409);
      expect(pastGraceJson.withinGraceWindow).toBe(false);
    });
  });

  // =========================================================================
  // Suite B: Scheduled Publishing
  // =========================================================================
  describe('Suite B — Scheduled Publishing', () => {
    async function seedDueScheduledHomework(db: FinalHardeningDb, env: Env) {
      const futureSched = Date.now() + 3600_000;
      const createRes = await handleCreateHomeworkV2(
        teacher1,
        new Request('https://tanweer.test/api/v2/teacher/homeworks', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            groupId: 'g_10a',
            subjectId: 'sub_math',
            title: 'واجب مجدول للاختبار',
            dueDate: '2026-12-31',
            kind: 'INTERACTIVE',
            status: 'SCHEDULED',
            scheduledPublishAt: futureSched,
            questions: [
              {
                questionType: 'MCQ',
                promptText: '2 + 2 = ?',
                points: 5,
                options: [
                  { optionKey: 'a', optionText: '3', isCorrect: false },
                  { optionKey: 'b', optionText: '4', isCorrect: true },
                ],
              },
            ],
          }),
        }),
        env
      );
      expect(createRes.status).toBe(201);
      const json = (await createRes.json()) as any;
      const hw = db.homeworks.find(h => h.id === json.homeworkId);
      // Fast-forward past scheduled_publish_at
      hw.scheduled_publish_at = Date.now() - 5_000;
      return hw;
    }

    it('publishes due scheduled homework cleanly with version snapshot', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hw = await seedDueScheduledHomework(db, env);

      const summary = await publishDueScheduledHomeworks(env);
      expect(summary.publishedCount).toBe(1);
      expect(summary.failedCount).toBe(0);
      expect(hw.status).toBe('PUBLISHED');
      expect(hw.published_version_id).toBeTruthy();
      expect(hw.publish_lock_token).toBeNull();
      expect(db.homeworkVersions).toHaveLength(1);
    });

    it('recovers lock cleanly when a mid-flight step fails after claiming publish lock', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hw = await seedDueScheduledHomework(db, env);
      db.failBatchError = new Error('transient grading policies mid-flight step failure');

      const failedRun = await publishDueScheduledHomeworks(env);
      expect(failedRun.publishedCount).toBe(0);
      expect(failedRun.failedCount).toBe(1);
      expect(hw.status).toBe('SCHEDULED');
      expect(hw.published_version_id).toBeNull();
      expect(hw.publish_lock_token).toBeNull();
      expect(hw.publish_failure_reason).toContain('grading policies');

      // Retry after transient issue resolves
      db.failBatchError = null;
      const retryRun = await publishDueScheduledHomeworks(env);
      expect(retryRun.publishedCount).toBe(1);
      expect(hw.status).toBe('PUBLISHED');
      expect(hw.published_version_id).toBeTruthy();
    });

    it('never leaves PUBLISHED status without version when db.batch fails', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hw = await seedDueScheduledHomework(db, env);
      db.failBatchError = new Error('D1 batch atomic abort');

      const summary = await publishDueScheduledHomeworks(env);
      expect(summary.failedCount).toBe(1);
      expect(summary.publishedCount).toBe(0);
      expect(hw.status).toBe('SCHEDULED');
      expect(hw.published_version_id).toBeNull();
      expect(hw.publish_lock_token).toBeNull();
      expect(hw.publish_failure_reason).toContain('D1 batch atomic abort');
      expect(db.homeworkVersions).toHaveLength(0);
    });

    it('prevents double publish when two workers race on the same due homework and ignores locked rows', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hw = await seedDueScheduledHomework(db, env);

      const [r1, r2] = await Promise.all([
        publishDueScheduledHomeworks(env),
        publishDueScheduledHomeworks(env),
      ]);

      expect(r1.publishedCount + r2.publishedCount).toBe(1);
      expect(db.homeworkVersions).toHaveLength(1);
      expect(hw.status).toBe('PUBLISHED');
      expect(hw.published_version_id).toBe(db.homeworkVersions[0].id);

      // Verify existing published_version_id is untouched on statusConflict
      const preservedVerId = hw.published_version_id;
      const conflictRes = await handlePublishHomeworkV2(
        hw.id,
        teacher1,
        env,
        new Request('https://tanweer.test/publish', { method: 'POST', body: '{}' })
      );
      expect(conflictRes.status).toBe(200);
      const conflictJson = (await conflictRes.json()) as any;
      expect(conflictJson.duplicate).toBe(true);
      expect(hw.published_version_id).toBe(preservedVerId);

      // Direct statusConflict during active publish lock
      const db2 = new FinalHardeningDb();
      const env2 = makeEnv(db2);
      const hw2 = await seedDueScheduledHomework(db2, env2);
      hw2.publish_lock_token = 'other_worker_lock';
      hw2.publish_lock_expires_at = Date.now() + 60_000;
      const lockedAttempt = await handlePublishHomeworkV2(
        hw2.id,
        teacher1,
        env2,
        new Request('https://tanweer.test/publish', { method: 'POST', body: '{}' })
      );
      expect(lockedAttempt.status).toBe(409);
      expect(hw2.published_version_id).toBeNull();
      expect(hw2.status).toBe('SCHEDULED');
    });
  });

  // =========================================================================
  // Suite C: Preview Security
  // =========================================================================
  describe('Suite C — Preview Security', () => {
    async function stageDraftWithStudentAttempt(db: FinalHardeningDb, env: Env) {
      const created = await seedPublishedQuizHomework(db, env);
      const hwId = created.homeworkId as string;

      // Student starts attempt -> creates real impact requiring preview confirmation
      await handleStartOrResumeAttemptV2(hwId, student1, env);

      // Stage v2 draft
      const stageRes = await handleCreateOrUpdateDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/draft-version', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            title: 'نسخة محدثة 2',
            publishReason: 'تصحيح صياغة السؤال',
          }),
        }),
        env
      );
      expect(stageRes.status).toBe(200);
      return hwId;
    }

    it('enforces preview token presence, correctness, expiry, teacher ownership, and draftHash match', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hwId = await stageDraftWithStudentAttempt(db, env);

      // 1. Missing token
      const missingRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({}),
        }),
        env
      );
      expect(missingRes.status).toBe(409);

      // Preview by teacher1 -> issues valid receipt
      const prevRes = await handlePreviewDraftVersionV2(hwId, teacher1, env);
      expect(prevRes.status).toBe(200);
      const prevJson = (await prevRes.json()) as any;
      const tok1 = prevJson.previewToken as string;
      expect(tok1).toBeTruthy();

      // 2. Wrong token
      const wrongRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ previewToken: 'hwpv_forged_wrong' }),
        }),
        env
      );
      expect(wrongRes.status).toBe(409);

      // 3. Another teacher cannot reuse teacher1's preview token
      const otherTeacherRes = await handlePublishDraftVersionV2(
        hwId,
        teacher2,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ previewToken: tok1 }),
        }),
        env
      );
      expect(otherTeacherRes.status).toBe(409);

      // 4. Expired token rejected
      db.homeworkVersionPreviews[0].expires_at = Date.now() - 1000;
      const expiredRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ previewToken: tok1 }),
        }),
        env
      );
      expect(expiredRes.status).toBe(409);

      // Refresh preview by teacher1, then mutate draft so draftHash changes -> old token rejected
      const prev2Res = await handlePreviewDraftVersionV2(hwId, teacher1, env);
      const tok2 = ((await prev2Res.json()) as any).previewToken as string;

      await handleCreateOrUpdateDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/draft-version', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ title: 'نسخة معدلة بعد المعاينة' }),
        }),
        env
      );
      const staleHashRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ previewToken: tok2 }),
        }),
        env
      );
      expect(staleHashRes.status).toBe(409);

      // Re-preview after edit -> publishes cleanly
      const prev3Res = await handlePreviewDraftVersionV2(hwId, teacher1, env);
      const tok3 = ((await prev3Res.json()) as any).previewToken as string;
      const okRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ previewToken: tok3 }),
        }),
        env
      );
      expect(okRes.status).toBe(200);
    });

    it('fails closed on D1 receipt save failure, impact query failure, and missing preview table in production', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const hwId = await stageDraftWithStudentAttempt(db, env);

      // D1 receipt save returns 0 changes
      db.failPreviewInsertZeroChanges = true;
      await expect(handlePreviewDraftVersionV2(hwId, teacher1, env)).rejects.toThrow();
      db.failPreviewInsertZeroChanges = false;

      // D1 student-impact query fails in preview & publish
      db.failImpactCountQuery = true;
      await expect(handlePreviewDraftVersionV2(hwId, teacher1, env)).rejects.toThrow('D1 preview impact query failed');
      await expect(
        handlePublishDraftVersionV2(
          hwId,
          teacher1,
          new Request('https://tanweer.test/publish-draft', { method: 'POST', body: '{}' }),
          env
        )
      ).rejects.toThrow('D1 student impact count query failed');
      db.failImpactCountQuery = false;

      // Missing homework_version_previews table MUST fail closed in production
      db.failPreviewTableMissing = true;
      await expect(handlePreviewDraftVersionV2(hwId, teacher1, env)).rejects.toThrow('no such table');
      await expect(
        handlePublishDraftVersionV2(
          hwId,
          teacher1,
          new Request('https://tanweer.test/publish-draft', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ previewToken: 'hwpv_any' }),
          }),
          env
        )
      ).rejects.toThrow('no such table');
    });
  });

  // =========================================================================
  // Suite D: Idempotency
  // =========================================================================
  describe('Suite D — Publish Idempotency', () => {
    it('scopes idempotency by version_id and permits reusing the same key across v1 and v2', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);

      const createDraft = await handleCreateHomeworkV2(
        teacher1,
        new Request('https://tanweer.test/api/v2/teacher/homeworks', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            groupId: 'g_10a',
            subjectId: 'sub_math',
            title: 'واجب تدرج إصدارات',
            dueDate: '2026-12-31',
            kind: 'INTERACTIVE',
            status: 'DRAFT',
            questions: [
              {
                questionType: 'TRUE_FALSE',
                promptText: 'الأرض كروية',
                points: 5,
                options: [
                  { optionKey: 't', optionText: 'صح', isCorrect: true },
                  { optionKey: 'f', optionText: 'خطأ', isCorrect: false },
                ],
              },
            ],
          }),
        }),
        env
      );
      const hwId = ((await createDraft.json()) as any).homeworkId as string;

      // Publish v1 with shared_key_123
      const pubV1 = await handlePublishHomeworkV2(
        hwId,
        teacher1,
        env,
        new Request('https://tanweer.test/publish', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'shared_key_123' },
          body: JSON.stringify({}),
        })
      );
      expect(pubV1.status).toBe(200);
      const pubV1Json = (await pubV1.json()) as any;
      expect(pubV1Json.versionNumber).toBe(1);

      // Stage v2 draft and publish v2 with the EXACT SAME key shared_key_123
      const stageRes = await handleCreateOrUpdateDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/draft-version', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ title: 'الواجب - الإصدار 2' }),
        }),
        env
      );
      const draftVerId = ((await stageRes.json()) as any).draftVersionId as string;

      const pubV2 = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'shared_key_123' },
          body: JSON.stringify({}),
        }),
        env
      );
      expect(pubV2.status).toBe(200);
      const pubV2Json = (await pubV2.json()) as any;
      expect(pubV2Json.versionNumber).toBe(2);
      expect(pubV2Json.publishedVersionId).toBe(draftVerId);
      expect(db.homeworkPublishIdempotency).toHaveLength(2);
    });

    it('blocks active PROCESSING lease (409), recovers expired orphaned PROCESSING lease, propagates D1 failure, and releases after batch failure', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const created = await seedPublishedQuizHomework(db, env);
      const hwId = created.homeworkId as string;

      const stageRes = await handleCreateOrUpdateDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/draft-version', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ title: 'إصدار لاختبار التعافي' }),
        }),
        env
      );
      const draftVerId = ((await stageRes.json()) as any).draftVersionId as string;

      // Active orphan PROCESSING record -> 409 PUBLISH_IN_PROGRESS
      db.homeworkPublishIdempotency.push({
        homework_id: hwId,
        version_id: draftVerId,
        idempotency_key: 'idem_lease',
        response_json: '{}',
        status: 'PROCESSING',
        created_at: Date.now() - 5_000,
        updated_at: Date.now() - 5_000,
      });

      const activeBlockRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'idem_lease' },
          body: JSON.stringify({}),
        }),
        env
      );
      expect(activeBlockRes.status).toBe(409);

      // Fail batch once after lease expires -> MUST release both lock and idempotency PROCESSING row
      db.homeworkPublishIdempotency[0].updated_at = Date.now() - 90_000;
      db.failBatchError = new Error('transient batch failure');
      await expect(
        handlePublishDraftVersionV2(
          hwId,
          teacher1,
          new Request('https://tanweer.test/publish-draft', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'idem_lease' },
            body: JSON.stringify({}),
          }),
          env
        )
      ).rejects.toThrow('transient batch failure');
      expect(db.homeworkPublishIdempotency).toHaveLength(0);
      expect(db.homeworks[0].publish_lock_token).toBeNull();

      // D1 error in production propagates instead of silently proceeding without idempotency
      db.failBatchError = null;
      db.failIdempotencyQuery = true;
      await expect(
        handlePublishDraftVersionV2(
          hwId,
          teacher1,
          new Request('https://tanweer.test/publish-draft', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'idem_lease' },
            body: JSON.stringify({}),
          }),
          env
        )
      ).rejects.toThrow('D1 idempotency');

      // Clear D1 fault -> retry with same key succeeds and finalizes COMPLETED
      db.failIdempotencyQuery = false;
      const recoveredRes = await handlePublishDraftVersionV2(
        hwId,
        teacher1,
        new Request('https://tanweer.test/publish-draft', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'idem_lease' },
          body: JSON.stringify({}),
        }),
        env
      );
      expect(recoveredRes.status).toBe(200);
      expect(db.homeworkPublishIdempotency[0].status).toBe('COMPLETED');
    });
  });

  // =========================================================================
  // Suite E: Lesson Progress
  // =========================================================================
  describe('Suite E — Lesson Progress Proof & Legacy Re-evaluation', () => {
    async function seedStudentSession(db: FinalHardeningDb, rawToken = 'stu1_media_tok') {
      const tokenHash = await hashString(rawToken, 'test_session_pepper');
      db.sessions.push({
        id: 'sess_stu1',
        user_id: 'stu_1',
        device_id: 'dev_stu1',
        refresh_token_hash: tokenHash,
        expires_at: Date.now() + 3600_000,
      });
      return rawToken;
    }

    it('rejects missing HMAC secret, D1 insert failure, and D1 verify failure fail-closed', async () => {
      const db = new FinalHardeningDb();
      const rawToken = await seedStudentSession(db);

      // 1. Missing HMAC secret -> media endpoint flags X-Tanweer-Receipt-Unavailable: 1 and NEVER mints fake receipt
      const noSecretEnv = makeEnv(db, { LESSON_PROGRESS_RECEIPT_SECRET: '' });
      const mediaNoSecret = await handleGetMedia(
        'med_pg_1',
        new Request('https://tanweer.test/api/v1/media/med_pg_1?contentId=cnt_1', {
          headers: { Authorization: `Bearer ${rawToken}` },
        }),
        noSecretEnv
      );
      expect(mediaNoSecret.status).toBe(200);
      expect(mediaNoSecret.headers.get('X-Tanweer-Page-Receipt')).toBeNull();
      expect(mediaNoSecret.headers.get('X-Tanweer-Receipt-Unavailable')).toBe('1');

      // Direct view/progress call with missing secret returns 503 LESSON_PROGRESS_CONFIG_ERROR
      const env = makeEnv(db);
      const validMediaRes = await handleGetMedia(
        'med_pg_1',
        new Request('https://tanweer.test/api/v1/media/med_pg_1?contentId=cnt_1', {
          headers: { Authorization: `Bearer ${rawToken}` },
        }),
        env
      );
      const realReceipt = validMediaRes.headers.get('X-Tanweer-Page-Receipt')!;
      expect(realReceipt).toBeTruthy();

      const viewMissingSecret = await handleRecordLessonPageView(
        'cnt_1',
        'pg_1',
        student1,
        new Request('https://tanweer.test/view', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewReceipt: realReceipt }),
        }),
        noSecretEnv
      );
      expect(viewMissingSecret.status).toBe(503);
      expect(((await viewMissingSecret.json()) as any).error.code).toBe('LESSON_PROGRESS_CONFIG_ERROR');

      // 2. D1 insert receipt failure -> no receipt header emitted
      db.failReceiptInsertError = true;
      const mediaInsertFail = await handleGetMedia(
        'med_pg_2',
        new Request('https://tanweer.test/api/v1/media/med_pg_2?contentId=cnt_1', {
          headers: { Authorization: `Bearer ${rawToken}` },
        }),
        env
      );
      expect(mediaInsertFail.headers.get('X-Tanweer-Page-Receipt')).toBeNull();
      expect(mediaInsertFail.headers.get('X-Tanweer-Receipt-Unavailable')).toBe('1');
      db.failReceiptInsertError = false;

      // 3. D1 verify receipt failure -> 503 LESSON_PROGRESS_VERIFICATION_UNAVAILABLE & zero views recorded
      db.failReceiptVerifyError = true;
      const viewVerifyFail = await handleRecordLessonPageView(
        'cnt_1',
        'pg_1',
        student1,
        new Request('https://tanweer.test/view', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewReceipt: realReceipt }),
        }),
        env
      );
      expect(viewVerifyFail.status).toBe(503);
      expect(db.studentContentPageViews).toHaveLength(0);
    });

    it('blocks /open and raw pageId forging, mints receipt only on real media fetch, rejects single-use replay, and demotes legacy completion', async () => {
      const db = new FinalHardeningDb();
      const env = makeEnv(db);
      const rawToken = await seedStudentSession(db);

      // 1. /open never issues a receipt
      const openRes = await handleOpenLessonPage('cnt_1', 'pg_1', student1, env);
      expect(openRes.status).toBe(403);
      expect(((await openRes.json()) as any).error.code).toBe('MEDIA_FETCH_REQUIRED');

      // Submitting raw viewedPageIds without receipts is blocked
      const rawProgressRes = await handleRecordStudentContentProgress(
        'cnt_1',
        student1,
        new Request('https://tanweer.test/progress', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewedPageIds: ['pg_1', 'pg_2'] }),
        }),
        env
      );
      expect(rawProgressRes.status).toBe(403);

      // 2. Seed legacy pre-receipt completion (proof_version=1, receipt_id=NULL, is_completed=1)
      db.studentContentPageViews.push(
        { content_id: 'cnt_1', student_id: 'stu_1', page_id: 'pg_1', group_id: 'g_10a', receipt_id: null, proof_version: 1 },
        { content_id: 'cnt_1', student_id: 'stu_1', page_id: 'pg_2', group_id: 'g_10a', receipt_id: null, proof_version: 1 }
      );
      db.studentContentProgress.push({
        content_id: 'cnt_1',
        student_id: 'stu_1',
        group_id: 'g_10a',
        first_viewed_at: 1000,
        last_viewed_at: 2000,
        progress_percent: 100,
        viewed_pages_count: 2,
        total_pages_count: 2,
        is_completed: 1,
        completed_at: 2000,
        completion_method: 'LEGACY_CLIENT',
        progress_stage: 'LEGACY_UNVERIFIED',
        completion_policy: 'LEGACY_UNVERIFIED_PAGES',
        last_verified_page_id: null,
      });

      const legacyReadRes = await handleGetMyContentProgress('g_10a', student1, env);
      const legacyReadJson = (await legacyReadRes.json()) as any;
      expect(legacyReadJson.items[0].isCompleted).toBe(false);
      expect(legacyReadJson.items[0].viewedPagesCount).toBe(0);
      expect(legacyReadJson.items[0].progressStage).toBe('LEGACY_UNVERIFIED');

      // 3. Fetch real media for pg_1 -> mints single-use receipt -> verify 50% and NOT completed (demoting legacy 100%)
      const mediaPg1 = await handleGetMedia(
        'med_pg_1',
        new Request('https://tanweer.test/api/v1/media/med_pg_1?contentId=cnt_1', {
          headers: { Authorization: `Bearer ${rawToken}` },
        }),
        env
      );
      const pg1Receipt = mediaPg1.headers.get('X-Tanweer-Page-Receipt')!;
      const viewPg1 = await handleRecordLessonPageView(
        'cnt_1',
        'pg_1',
        student1,
        new Request('https://tanweer.test/view', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewReceipt: pg1Receipt }),
        }),
        env
      );
      expect(viewPg1.status).toBe(200);
      const prog1 = ((await viewPg1.json()) as any).progress;
      expect(prog1.viewedPagesCount).toBe(1);
      expect(prog1.totalPagesCount).toBe(2);
      expect(prog1.progressPercent).toBe(50);
      expect(prog1.isCompleted).toBe(false);

      // 4. Replay of single-use receipt is blocked
      const replayView = await handleRecordLessonPageView(
        'cnt_1',
        'pg_1',
        student1,
        new Request('https://tanweer.test/view', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ viewReceipt: pg1Receipt }),
        }),
        env
      );
      expect(replayView.status).toBe(403);
      expect(((await replayView.json()) as any).error.code).toBe('UNVERIFIED_PAGE_VIEW_PROOF');
    });
  });

  // =========================================================================
  // Suite F: Push Delivery & Cron
  // =========================================================================
  describe('Suite F — Push Delivery Failure Matrix & Cron Telemetry', () => {
    async function basePushParams(db: FinalHardeningDb, overrides: Partial<Env> = {}) {
      const saJson = await createTestServiceAccountJson();
      const env = makeEnv(db, {
        FCM_PROJECT_ID: 'tanweer-b2e3d',
        FCM_SERVICE_ACCOUNT_JSON: saJson,
        ...overrides,
      });
      db.notifications.push({
        id: 'notif_1',
        user_id: 'stu_1',
        type: 'HOMEWORK_PUBLISHED',
        title: 'واجب جديد',
        body: 'تم نشر واجب الرياضيات',
        title_en: 'New Homework',
        body_en: 'Math homework published',
        related_id: 'hw_1',
        group_id: 'g_10a',
        created_at: Date.now(),
      });
      const notifMap = new Map([['stu_1', 'notif_1']]);
      return { env, notifMap };
    }

    it('schedules user-level retry on D1 device query failure and recovers via retry fanout', async () => {
      const db = new FinalHardeningDb();
      const { env, notifMap } = await basePushParams(db);
      db.failDeviceQueryError = true;

      let callCount = 0;
      vi.stubGlobal(
        'fetch',
        vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
          callCount++;
          const url = String(input);
          if (url.includes('oauth2.googleapis.com')) {
            return new Response(JSON.stringify({ access_token: 'tok_mock', expires_in: 3600 }), { status: 200 });
          }
          const payload = JSON.parse(String(init?.body || '{}'));
          // Strictly data-only HIGH priority payload
          expect(payload.message.notification).toBeUndefined();
          expect(payload.message.android?.notification).toBeUndefined();
          expect(payload.message.android?.priority).toBe('HIGH');
          return new Response(JSON.stringify({ name: `projects/tanweer-b2e3d/messages/${callCount}` }), { status: 200 });
        })
      );

      const failRes = await sendPushToUsers(env, {
        notificationIdsByUser: notifMap,
        userIds: ['stu_1'],
        title: 'واجب جديد',
        body: 'تفاصيل',
        eventType: 'HOMEWORK_PUBLISHED',
        homeworkId: 'hw_1',
        groupId: 'g_10a',
      });
      expect(failRes.deviceQueryFailed).toBe(true);
      expect(failRes.retryScheduledCount).toBe(1);
      expect(db.pushDeliveryLog[0].error_code).toBe('DEVICE_QUERY_ERROR');
      expect(db.pushDeliveryLog[0].device_id).toBeNull();

      // Recover connectivity -> retryPendingPushDeliveries fans out to stu_1 devices
      db.failDeviceQueryError = false;
      db.pushDeliveryLog[0].next_retry_at = Date.now() - 1000;
      const retryRes = await retryPendingPushDeliveries(env);
      expect(retryRes.processed).toBe(1);
      expect(retryRes.sentCount).toBe(1);
      expect(db.pushDeliveryLog[0].status).toBe('SENT');
    });

    it('handles OAuth failure, FCM 400/401/403/404/410/429/5xx, network timeout, zero device, invalidated token, and revoked membership', async () => {
      const db = new FinalHardeningDb();
      const { env, notifMap } = await basePushParams(db);

      // 1. OAuth failure -> RETRY_SCHEDULED OAUTH2_TOKEN_ERROR
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => new Response('invalid_grant', { status: 400 }))
      );
      const oauthFail = await sendPushToUsers(env, {
        notificationIdsByUser: notifMap,
        userIds: ['stu_1'],
        title: 'واجب',
        body: 'نص',
        eventType: 'HOMEWORK_PUBLISHED',
        homeworkId: 'hw_1',
        groupId: 'g_10a',
      });
      expect(oauthFail.retryScheduledCount).toBe(1);
      expect(db.pushDeliveryLog[0].error_code).toBe('OAUTH2_TOKEN_ERROR');

      // Matrix across FCM HTTP statuses with valid OAuth token
      const statuses = [
        { http: 400, body: JSON.stringify({ error: { status: 'INVALID_ARGUMENT' } }), expectedStatus: 'FAILED', clearsToken: false },
        { http: 401, body: 'Unauthorized', expectedStatus: 'FAILED', clearsToken: false },
        { http: 403, body: 'SenderIdMismatch', expectedStatus: 'FAILED', clearsToken: false },
        { http: 404, body: JSON.stringify({ error: { details: [{ errorCode: 'UNREGISTERED' }] } }), expectedStatus: 'INVALID_TOKEN', clearsToken: true },
        { http: 410, body: 'Gone', expectedStatus: 'INVALID_TOKEN', clearsToken: true },
        { http: 429, body: 'QuotaExceeded', expectedStatus: 'RETRY_SCHEDULED', clearsToken: false },
        { http: 503, body: 'Unavailable', expectedStatus: 'RETRY_SCHEDULED', clearsToken: false },
      ];

      for (const s of statuses) {
        clearPushTokenCacheForTests();
        db.pushDeliveryLog = [];
        db.devices[0].push_token = `tok_${s.http}`;
        vi.stubGlobal(
          'fetch',
          vi.fn(async (input: RequestInfo | URL) => {
            if (String(input).includes('oauth2.googleapis.com')) {
              return new Response(JSON.stringify({ access_token: 'ok_tok', expires_in: 3600 }), { status: 200 });
            }
            return new Response(s.body, { status: s.http });
          })
        );

        await sendPushToUsers(env, {
          notificationIdsByUser: notifMap,
          userIds: ['stu_1'],
          title: 'واجب',
          body: 'نص',
          eventType: 'HOMEWORK_PUBLISHED',
          homeworkId: 'hw_1',
          groupId: 'g_10a',
        });
        expect(db.pushDeliveryLog[0].status).toBe(s.expectedStatus);
        if (s.clearsToken) {
          expect(db.devices[0].push_token).toBeNull();
        } else {
          expect(db.devices[0].push_token).toBe(`tok_${s.http}`);
        }
      }

      // Network Timeout -> RETRY_SCHEDULED then retry succeeds on recovery
      db.pushDeliveryLog = [];
      db.devices[0].push_token = 'tok_retry_net';
      let timeoutPhase = true;
      vi.stubGlobal(
        'fetch',
        vi.fn(async (input: RequestInfo | URL) => {
          if (String(input).includes('oauth2.googleapis.com')) {
            return new Response(JSON.stringify({ access_token: 'ok_tok', expires_in: 3600 }), { status: 200 });
          }
          if (timeoutPhase) throw new Error('AbortError: network timeout');
          return new Response(JSON.stringify({ name: 'projects/tanweer-b2e3d/messages/recovered' }), { status: 200 });
        })
      );

      await sendPushToUsers(env, {
        notificationIdsByUser: notifMap,
        userIds: ['stu_1'],
        title: 'واجب',
        body: 'نص',
        eventType: 'HOMEWORK_PUBLISHED',
        homeworkId: 'hw_1',
        groupId: 'g_10a',
      });
      expect(db.pushDeliveryLog[0].status).toBe('RETRY_SCHEDULED');
      expect(db.pushDeliveryLog[0].error_code).toBe('NETWORK_ERROR');

      timeoutPhase = false;
      db.pushDeliveryLog[0].next_retry_at = Date.now() - 1000;
      const retryRecovered = await retryPendingPushDeliveries(env);
      expect(retryRecovered.sentCount).toBe(1);
      expect(db.pushDeliveryLog[0].status).toBe('SENT');

      // Zero active devices on retry -> NO_ACTIVE_DEVICE
      db.devices[0].push_token = null;
      db.pushDeliveryLog.push({
        id: 'plog_no_dev',
        notification_id: 'notif_1',
        user_id: 'stu_1',
        device_id: null,
        event_type: 'HOMEWORK_PUBLISHED',
        status: 'RETRY_SCHEDULED',
        attempts: 1,
        next_retry_at: Date.now() - 1000,
      });
      db.pushDeliveryLog.push({
        id: 'plog_cleared_tok',
        notification_id: 'notif_1',
        user_id: 'stu_1',
        device_id: 'dev_stu1',
        event_type: 'HOMEWORK_PUBLISHED',
        status: 'RETRY_SCHEDULED',
        attempts: 1,
        next_retry_at: Date.now() - 1000,
      });
      const noDevRetry = await retryPendingPushDeliveries(env);
      expect(noDevRetry.failedCount).toBe(2);
      expect(db.pushDeliveryLog.find(p => p.id === 'plog_no_dev')?.error_code).toBe('NO_ACTIVE_DEVICE');
      expect(db.pushDeliveryLog.find(p => p.id === 'plog_cleared_tok')?.error_code).toBe('NO_ACTIVE_DEVICE');

      // Membership revoked stops both direct send and retries
      db.devices[0].push_token = 'tok_restored';
      db.groupMembers = db.groupMembers.filter(m => m.user_id !== 'stu_1');
      let fcmCalledForRevoked = 0;
      vi.stubGlobal(
        'fetch',
        vi.fn(async (input: RequestInfo | URL) => {
          if (String(input).includes('oauth2.googleapis.com')) {
            return new Response(JSON.stringify({ access_token: 'ok_tok', expires_in: 3600 }), { status: 200 });
          }
          fcmCalledForRevoked++;
          return new Response(JSON.stringify({ name: 'msg' }), { status: 200 });
        })
      );
      const revokedDirect = await sendPushToUsers(env, {
        notificationIdsByUser: notifMap,
        userIds: ['stu_1'],
        title: 'واجب',
        body: 'نص',
        eventType: 'HOMEWORK_PUBLISHED',
        homeworkId: 'hw_1',
        groupId: 'g_10a',
      });
      expect(revokedDirect.sentCount).toBe(0);
      expect(fcmCalledForRevoked).toBe(0);

      db.pushDeliveryLog = [
        {
          id: 'plog_revoked_retry',
          notification_id: 'notif_1',
          user_id: 'stu_1',
          device_id: 'dev_stu1',
          event_type: 'HOMEWORK_PUBLISHED',
          status: 'RETRY_SCHEDULED',
          attempts: 1,
          next_retry_at: Date.now() - 1000,
        },
      ];
      const revokedRetry = await retryPendingPushDeliveries(env);
      expect(revokedRetry.failedCount).toBe(1);
      expect(fcmCalledForRevoked).toBe(0);
      expect(db.pushDeliveryLog[0].error_code).toBe('MEMBERSHIP_REVOKED');
    });

    it('honors notification preferences in sendPushToUsers & retry and persists cron_execution_log', async () => {
      const db = new FinalHardeningDb();
      const { env, notifMap } = await basePushParams(db);
      db.users.stu_1.notify_homework = 0;

      vi.stubGlobal(
        'fetch',
        vi.fn(async (input: RequestInfo | URL) => {
          if (String(input).includes('oauth2.googleapis.com')) {
            return new Response(JSON.stringify({ access_token: 'ok_tok', expires_in: 3600 }), { status: 200 });
          }
          return new Response(JSON.stringify({ name: 'msg' }), { status: 200 });
        })
      );

      const skippedDirect = await sendPushToUsers(env, {
        notificationIdsByUser: notifMap,
        userIds: ['stu_1'],
        title: 'واجب',
        body: 'نص',
        eventType: 'HOMEWORK_PUBLISHED',
        homeworkId: 'hw_1',
        groupId: 'g_10a',
      });
      expect(skippedDirect.sentCount).toBe(0);

      db.pushDeliveryLog.push({
        id: 'plog_pref',
        notification_id: 'notif_1',
        user_id: 'stu_1',
        device_id: 'dev_stu1',
        event_type: 'HOMEWORK_PUBLISHED',
        status: 'RETRY_SCHEDULED',
        attempts: 1,
        next_retry_at: Date.now() - 1000,
      });
      const skippedRetry = await retryPendingPushDeliveries(env);
      expect(skippedRetry.skippedByPreferenceCount).toBe(1);
      expect(db.pushDeliveryLog[0].status).toBe('SKIPPED_PREFERENCE');

      // Verify runScheduledCronJobs persists cron_execution_log for both jobs and captures rejections
      clearPushTokenCacheForTests();
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => new Response('oauth down', { status: 500 }))
      );
      const cronRes = await runScheduledCronJobs(env);
      expect(cronRes.homework.status).toBe('OK');
      expect(cronRes.pushRetry.status).toBe('FAILED');
      expect(cronRes.pushRetry.error).toContain('OAuth2');
      expect(db.cronExecutionLog).toHaveLength(2);
      expect(db.cronExecutionLog.find(r => r.job_name === 'publish_due_scheduled_homeworks')?.status).toBe('OK');
      expect(db.cronExecutionLog.find(r => r.job_name === 'retry_pending_push_deliveries')?.status).toBe('FAILED');
    });
  });
});
