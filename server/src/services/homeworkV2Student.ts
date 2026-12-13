import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role } from '../lib/roles';
import { validateMediaAttachmentAccess } from './media';
import {
  authorizeTeacherForSubject,
  isLiveActiveUser,
  verifyActiveStudentMember,
} from './homeworkAuth';
import { AttemptShufflePlan, buildAttemptShufflePlan } from './homeworkShuffle';
import {
  StoredOptionRecord,
  StoredQuestionKey,
  StoredQuestionRecord,
  gradeQuestionAnswer,
} from './homeworkGrading';

export const ATTEMPT_EXPIRY_GRACE_PERIOD_MS = 15_000;

function computeHomeworkDueTs(dueDate: string, dueAt: number | null): number | null {
  if (typeof dueAt === 'number' && Number.isFinite(dueAt)) return dueAt;
  const parsed = Date.parse(`${dueDate}T23:59:59Z`);
  return Number.isFinite(parsed) ? parsed : null;
}

async function gradeAndFinalizeAttempt(params: {
  db: D1Database;
  homeworkId: string;
  attempt: any;
  hw: any;
  resolved: ReturnType<typeof resolveEffectiveVersionPolicy>;
  user: UserContext;
  incomingAnswers?: Array<{ questionId: string; payload: unknown }>;
  idempotencyKey?: string | null;
  finalizedAt: number;
  expiredAutoFinalize?: boolean;
}): Promise<
  | { ok: true; status: string; reviewStatus: string; autoScoreSum: number; maxScoreSum: number; pct: number; awaitsTeacherApproval: boolean }
  | { ok: false; code: string; message: string; statusCode: number }
> {
  const { db, homeworkId, attempt, hw, resolved, user, incomingAnswers, idempotencyKey, finalizedAt, expiredAutoFinalize } = params;
  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  const isLate = dueTs !== null && finalizedAt > dueTs;

  const questions = (await db.prepare(
    `SELECT id, question_type, points, config_json
     FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, attempt.version_id ?? null, attempt.version_id ?? null)
    .all<StoredQuestionRecord>()).results || [];

  const draftRows = (await db.prepare(
    `SELECT question_id, answer_payload_json FROM homework_answers WHERE attempt_id = ?`
  ).bind(attempt.id).all<{ question_id: string; answer_payload_json: string | null }>()).results || [];

  const answerPayloadByQ = new Map<string, unknown>();
  for (const d of draftRows) {
    if (d.answer_payload_json) {
      try {
        answerPayloadByQ.set(d.question_id, JSON.parse(d.answer_payload_json));
      } catch {}
    }
  }
  if (!expiredAutoFinalize && Array.isArray(incomingAnswers)) {
    for (const incoming of incomingAnswers) {
      if (incoming?.questionId) {
        answerPayloadByQ.set(incoming.questionId, incoming.payload);
      }
    }
  }

  let autoScoreSum = 0;
  let maxScoreSum = 0;
  let anyNeedsReview = false;

  for (const q of questions) {
    maxScoreSum += Number(q.points || 0);
    const opts = (await db.prepare(
      `SELECT id, question_id, option_key, option_text, right_id, right_text, sort_order
       FROM homework_question_options WHERE question_id = ? ORDER BY sort_order ASC`
    ).bind(q.id).all<StoredOptionRecord>()).results || [];

    const keyRow = await db.prepare(
      `SELECT answer_mode, key_json, rubric_points_json, accepted_alternates_json
       FROM homework_question_keys WHERE question_id = ? LIMIT 1`
    ).bind(q.id).first<{
      answer_mode: string;
      key_json: string;
      rubric_points_json: string | null;
      accepted_alternates_json: string | null;
    }>();

    const storedKey: StoredQuestionKey | null = keyRow
      ? {
          answerMode: keyRow.answer_mode,
          keyJson: keyRow.key_json,
          rubricPointsJson: keyRow.rubric_points_json,
          acceptedAlternatesJson: keyRow.accepted_alternates_json,
        }
      : null;

    const graded = gradeQuestionAnswer(q, opts, storedKey, answerPayloadByQ.get(q.id) ?? null);
    autoScoreSum += graded.awardedScore;
    if (graded.needsReview) anyNeedsReview = true;

    await db.prepare(
      `INSERT INTO homework_answers (
         id, attempt_id, question_id, question_type, original_answer_text,
         normalized_answer_text, selected_ids_json, answer_payload_json,
         similarity_score, auto_decision, decision_reason, auto_score,
         awarded_score, max_score, needs_review,
         matched_alternate_text, matched_keywords_json, achieved_points_json,
         missing_points_json, has_semantic_conflict, is_teacher_locked, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
       ON CONFLICT(attempt_id, question_id) DO UPDATE SET
         original_answer_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.original_answer_text ELSE excluded.original_answer_text END,
         normalized_answer_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.normalized_answer_text ELSE excluded.normalized_answer_text END,
         selected_ids_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.selected_ids_json ELSE excluded.selected_ids_json END,
         answer_payload_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.answer_payload_json ELSE excluded.answer_payload_json END,
         similarity_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.similarity_score ELSE excluded.similarity_score END,
         auto_decision = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.auto_decision ELSE excluded.auto_decision END,
         decision_reason = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.decision_reason ELSE excluded.decision_reason END,
         auto_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.auto_score ELSE excluded.auto_score END,
         awarded_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.awarded_score ELSE excluded.awarded_score END,
         max_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.max_score ELSE excluded.max_score END,
         needs_review = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.needs_review ELSE excluded.needs_review END,
         matched_alternate_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.matched_alternate_text ELSE excluded.matched_alternate_text END,
         matched_keywords_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.matched_keywords_json ELSE excluded.matched_keywords_json END,
         achieved_points_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.achieved_points_json ELSE excluded.achieved_points_json END,
         missing_points_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.missing_points_json ELSE excluded.missing_points_json END,
         has_semantic_conflict = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.has_semantic_conflict ELSE excluded.has_semantic_conflict END,
         updated_at = excluded.updated_at`
    ).bind(
      generateId('hwa'),
      attempt.id,
      q.id,
      q.question_type,
      graded.originalAnswerText,
      graded.normalizedAnswerText,
      graded.selectedIds ? JSON.stringify(graded.selectedIds) : null,
      JSON.stringify(graded.answerPayload),
      graded.similarityScore,
      graded.decision,
      graded.decisionReason,
      graded.autoScore,
      graded.awardedScore,
      graded.maxScore,
      graded.needsReview ? 1 : 0,
      graded.matchedAlternateText ?? null,
      JSON.stringify(graded.matchedKeywords || []),
      JSON.stringify(graded.achievedPoints || []),
      JSON.stringify(graded.missingPoints || []),
      graded.hasSemanticConflict ? 1 : 0,
      finalizedAt
    ).run();
  }

  autoScoreSum = Number(autoScoreSum.toFixed(2));
  maxScoreSum = Number(maxScoreSum.toFixed(2));
  const pct = maxScoreSum > 0 ? Number(((autoScoreSum / maxScoreSum) * 100).toFixed(1)) : 0;

  const isHybridNeedingNotebook = String(resolved.kind).toUpperCase() === 'HYBRID';
  const resultVisibility = String(resolved.resultVisibility || 'AFTER_REVIEW').toUpperCase();
  const awaitsTeacherApproval = anyNeedsReview || isHybridNeedingNotebook || resultVisibility === 'AFTER_REVIEW';

  const attemptStatus = awaitsTeacherApproval ? 'NEEDS_REVIEW' : 'GRADED';
  const reviewStatus = awaitsTeacherApproval ? 'PENDING_REVIEW' : 'APPROVED';
  const gradingStatus = anyNeedsReview ? 'NEEDS_REVIEW' : 'AUTO_GRADED';

  const updateRes = await db.prepare(
    `UPDATE homework_attempts
     SET status = ?, submitted_at = ?, is_late = ?, auto_score = ?,
         final_score = ?, max_score = ?, percentage = ?,
         review_status = ?, grading_status = ?,
         idempotency_key = COALESCE(?, idempotency_key), updated_at = ?
     WHERE id = ? AND status = 'IN_PROGRESS'`
  ).bind(
    attemptStatus,
    finalizedAt,
    isLate ? 1 : 0,
    autoScoreSum,
    awaitsTeacherApproval ? null : autoScoreSum,
    maxScoreSum,
    awaitsTeacherApproval ? null : pct,
    reviewStatus,
    gradingStatus,
    idempotencyKey ?? null,
    finalizedAt,
    attempt.id
  ).run();

  if ((updateRes.meta?.changes ?? 0) !== 1) {
    return {
      ok: false,
      code: 'ATTEMPT_ALREADY_FINALIZED',
      message: 'تم إغلاق أو تسليم هذه المحاولة بالفعل.',
      statusCode: 409,
    };
  }

  const progressStatus = awaitsTeacherApproval ? 'NEEDS_REVIEW' : 'GRADED';
  const approvedScoreForProgress = awaitsTeacherApproval ? null : autoScoreSum;
  const approvedPctForProgress = awaitsTeacherApproval ? null : pct;
  const approvedAtForProgress = awaitsTeacherApproval ? null : finalizedAt;

  await db.prepare(
    `INSERT INTO homework_student_progress (
       homework_id, student_id, group_id, status, opened_at, first_started_at,
       last_activity_at, submitted_at, approved_at, approved_score, max_score,
       approved_percentage, is_late, attempts_used, review_status, current_attempt_id, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(homework_id, student_id) DO UPDATE SET
       last_activity_at = excluded.last_activity_at,
       submitted_at = excluded.submitted_at,
       status = excluded.status,
       approved_at = excluded.approved_at,
       approved_score = excluded.approved_score,
       max_score = excluded.max_score,
       approved_percentage = excluded.approved_percentage,
       is_late = excluded.is_late,
       attempts_used = excluded.attempts_used,
       review_status = excluded.review_status,
       current_attempt_id = excluded.current_attempt_id,
       updated_at = excluded.updated_at`
  ).bind(
    homeworkId,
    user.userId,
    hw.group_id,
    progressStatus,
    finalizedAt,
    attempt.started_at,
    finalizedAt,
    finalizedAt,
    approvedAtForProgress,
    approvedScoreForProgress,
    maxScoreSum,
    approvedPctForProgress,
    isLate ? 1 : 0,
    Number(attempt.attempt_number || 1),
    reviewStatus,
    attempt.id,
    finalizedAt
  ).run();

  return {
    ok: true,
    status: attemptStatus,
    reviewStatus,
    autoScoreSum,
    maxScoreSum,
    pct,
    awaitsTeacherApproval,
  };
}

export function isResultVisibleToStudent(params: {
  resultVisibility: string | null;
  hwStatus: string;
  dueDate: string;
  dueAt: number | null;
  progressStatus: string | null;
  reviewStatus: string | null;
  now: number;
}): boolean {
  const mode = (params.resultVisibility || 'AFTER_REVIEW').toUpperCase();
  const status = (params.progressStatus || '').toUpperCase();
  const revStatus = (params.reviewStatus || '').toUpperCase();

  if (status === 'RETURNED' || revStatus === 'RETURNED') return false;

  if (mode === 'IMMEDIATE') {
    return status === 'GRADED' || revStatus === 'APPROVED';
  }
  if (mode === 'AFTER_REVIEW') {
    return status === 'GRADED' && revStatus === 'APPROVED';
  }
  if (mode === 'AFTER_CLOSE') {
    const dueTs = computeHomeworkDueTs(params.dueDate, params.dueAt);
    const closedOrPast = params.hwStatus === 'CLOSED' || (dueTs !== null && params.now > dueTs);
    return closedOrPast && (status === 'GRADED' || revStatus === 'APPROVED');
  }
  return false;
}

function resolveStudentCardStatus(params: {
  progressStatus: string | null;
  reviewStatus: string | null;
  submittedAt: number | null;
  dueDate: string;
  dueAt: number | null;
  hwStatus: string;
  now: number;
}): string {
  const status = (params.progressStatus || '').toUpperCase();
  if (status === 'RETURNED' || params.reviewStatus === 'RETURNED') return 'RETURNED';
  if (status === 'GRADED') return 'GRADED';
  if (status === 'NEEDS_REVIEW' || params.reviewStatus === 'PENDING_REVIEW') return 'PENDING_REVIEW';
  if (params.submittedAt != null || status === 'SUBMITTED' || status === 'PENDING_GRADING') {
    return 'SUBMITTED';
  }
  const dueTs = computeHomeworkDueTs(params.dueDate, params.dueAt);
  const pastDue = params.hwStatus === 'CLOSED' || (dueTs !== null && params.now > dueTs);
  if (pastDue) return 'MISSED';
  if (status === 'IN_PROGRESS') return 'IN_PROGRESS';
  if (status === 'OPENED') return 'OPENED';
  return 'NOT_STARTED';
}

function parseMediaUrlsJson(raw: unknown): string[] {
  if (Array.isArray(raw)) return raw.map(String);
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed = JSON.parse(raw);
      return Array.isArray(parsed) ? parsed.map(String) : [];
    } catch {
      return [];
    }
  }
  return [];
}

function extractInternalMediaId(value: string): string | null {
  try {
    const parsed = new URL(value, 'https://tanweer.invalid');
    const match = parsed.pathname.match(/^\/api\/v1\/media\/([A-Za-z0-9_-]+)(?:\.[A-Za-z0-9]+)?\/?$/);
    return match ? match[1] : null;
  } catch {
    return null;
  }
}

function parseJsonSafe<T>(raw: unknown, fallback: T): T {
  if (typeof raw !== 'string' || !raw.trim()) return fallback;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

async function loadHomeworkVersionRow(db: D1Database, versionId: string | null | undefined): Promise<any | null> {
  if (!versionId) return null;
  try {
    return await db.prepare(`SELECT * FROM homework_versions WHERE id = ? LIMIT 1`).bind(versionId).first<any>();
  } catch {
    return null;
  }
}

function resolveEffectiveVersionPolicy(hw: any, verRow: any | null) {
  const snap = parseJsonSafe<Record<string, any>>(verRow?.snapshot_json, {});
  return {
    versionId: verRow?.id ?? hw.published_version_id ?? null,
    versionNumber: verRow?.version_number != null
      ? Number(verRow.version_number)
      : (hw.published_version_id ? 1 : null),
    title: verRow?.title ?? snap.title ?? hw.title,
    details: verRow?.details !== undefined ? verRow.details : (snap.details !== undefined ? snap.details : (hw.details ?? null)),
    kind: verRow?.kind ?? snap.kind ?? hw.kind ?? 'NOTEBOOK',
    dueDate: verRow?.due_date ?? snap.dueDate ?? hw.due_date,
    dueAt: verRow?.due_at !== undefined ? verRow.due_at : (snap.dueAt !== undefined ? snap.dueAt : (hw.due_at ?? null)),
    availableFrom: verRow?.available_from !== undefined
      ? verRow.available_from
      : (snap.availableFrom !== undefined ? snap.availableFrom : (hw.available_from ?? null)),
    durationMinutes: verRow?.duration_minutes !== undefined
      ? verRow.duration_minutes
      : (snap.durationMinutes !== undefined ? snap.durationMinutes : (hw.duration_minutes ?? null)),
    maxAttempts: Number(verRow?.max_attempts ?? snap.maxAttempts ?? hw.max_attempts ?? 1),
    allowRetry: verRow ? Number(verRow.allow_retry ?? 0) === 1 : (snap.allowRetry !== undefined ? Boolean(snap.allowRetry) : hw.allow_retry === 1),
    allowLateSubmission: verRow
      ? Number(verRow.allow_late_submission ?? 1) !== 0
      : (snap.allowLateSubmission !== undefined ? Boolean(snap.allowLateSubmission) : hw.allow_late_submission !== 0),
    shuffleQuestions: verRow
      ? Number(verRow.shuffle_questions ?? 1) !== 0
      : (snap.shuffleQuestions !== undefined ? Boolean(snap.shuffleQuestions) : hw.shuffle_questions !== 0),
    shuffleOptions: verRow
      ? Number(verRow.shuffle_options ?? 1) !== 0
      : (snap.shuffleOptions !== undefined ? Boolean(snap.shuffleOptions) : hw.shuffle_options !== 0),
    resultVisibility: String(verRow?.result_visibility ?? snap.resultVisibility ?? hw.result_visibility ?? 'AFTER_REVIEW'),
    showCorrectAnswersAfterClose: verRow
      ? Number(verRow.show_correct_answers_after_close ?? 0) === 1
      : (snap.showCorrectAnswersAfterClose !== undefined
        ? Boolean(snap.showCorrectAnswersAfterClose)
        : hw.show_correct_answers_after_close === 1),
    allowResubmission: verRow
      ? Number(verRow.allow_resubmission ?? 1) !== 0
      : (snap.allowResubmission !== undefined ? Boolean(snap.allowResubmission) : hw.allow_resubmission !== 0),
    allowMultipleFiles: verRow
      ? Number(verRow.allow_multiple_files ?? 1) !== 0
      : (snap.allowMultipleFiles !== undefined ? Boolean(snap.allowMultipleFiles) : hw.allow_multiple_files !== 0),
    totalPoints: Number(verRow?.total_points ?? snap.totalPoints ?? hw.total_points ?? 0),
    mediaUrls: verRow?.media_urls_json
      ? parseMediaUrlsJson(verRow.media_urls_json)
      : (Array.isArray(snap.mediaUrls) ? snap.mediaUrls.map(String) : parseMediaUrlsJson(hw.media_urls)),
    snapshotQuestions: Array.isArray(snap.questions) ? snap.questions : null,
  };
}

export async function handleGetStudentHomeworksV2(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const url = new URL(request.url);
  const requestedGroupId = url.searchParams.get('groupId')?.trim() || '';
  const groupId = requestedGroupId ||
    user.defaultGroupId?.trim() ||
    (user.gradeId && user.sectionId ? `class_${user.gradeId}_${user.sectionId}` : '');

  if (!groupId) {
    return errorResponse('GROUP_REQUIRED', 'حدد الشعبة المطلوبة أولاً.', 400);
  }

  const memberCheck = await verifyActiveStudentMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;

  const subjectFilter = url.searchParams.get('subjectId')?.trim().toLowerCase() || '';
  const statusFilter = url.searchParams.get('status')?.trim().toUpperCase() || '';
  const query = url.searchParams.get('q')?.trim().toLowerCase() || '';
  const sortBy = url.searchParams.get('sort')?.trim().toLowerCase() || 'due_asc';

  const hwRows = (await env.DB.prepare(
    `SELECT h.id, h.group_id, h.subject_id, h.title, h.details, h.study_date, h.due_date, h.due_at,
            h.homework_mode, h.kind, h.status, h.available_from, h.duration_minutes,
            h.max_attempts, h.allow_retry, h.allow_late_submission, h.result_visibility,
            h.show_correct_answers_after_close, h.allow_resubmission, h.allow_multiple_files,
            h.total_points, h.published_at, h.published_version_id, h.created_at, h.media_urls, h.is_official,
            COALESCE(s.name_ar, h.subject_id) AS subject_name,
            COALESCE(s.icon, '📝') AS subject_icon,
            COALESCE(s.color_hex, '#00E5FF') AS color_hex,
            (SELECT COUNT(*) FROM homework_questions hq
             WHERE hq.homework_id = h.id
               AND (h.published_version_id IS NULL OR hq.version_id = h.published_version_id)) AS question_count
     FROM homeworks h
     LEFT JOIN subjects s ON s.id = h.subject_id
     WHERE h.group_id = ?
       AND h.status IN ('PUBLISHED', 'CLOSED')
     ORDER BY h.due_date ASC, h.created_at DESC`
  ).bind(groupId).all<any>()).results || [];

  const progRows = (await env.DB.prepare(
    `SELECT * FROM homework_student_progress WHERE group_id = ? AND student_id = ?`
  ).bind(groupId, user.userId).all<any>()).results || [];
  const progByHw = new Map(progRows.map(p => [p.homework_id, p]));

  const legacyCompletionRows = (await env.DB.prepare(
    `SELECT homework_id FROM homework_completions WHERE user_id = ?`
  ).bind(user.userId).all<{ homework_id: string }>()).results || [];
  const legacyCompletedSet = new Set(legacyCompletionRows.map(r => r.homework_id));

  const versionMap = new Map<string, any>();
  const studentAttemptVerByHw = new Map<string, string>();
  try {
    const stuAttRows = (await env.DB.prepare(
      `SELECT homework_id, version_id, status, attempt_number
       FROM homework_attempts
       WHERE group_id = ? AND student_id = ?
       ORDER BY attempt_number DESC`
    ).bind(groupId, user.userId).all<any>()).results || [];
    for (const a of stuAttRows) {
      if (a.version_id && (!studentAttemptVerByHw.has(a.homework_id) || a.status === 'IN_PROGRESS')) {
        studentAttemptVerByHw.set(a.homework_id, a.version_id);
      }
    }
    const verIds = Array.from(
      new Set([
        ...hwRows.map(h => h.published_version_id).filter(Boolean),
        ...Array.from(studentAttemptVerByHw.values()),
      ])
    );
    for (const vid of verIds) {
      const vr = await loadHomeworkVersionRow(env.DB, vid);
      if (vr) versionMap.set(vid, vr);
    }
  } catch {}

  const now = Date.now();
  const subjectCounts = new Map<string, {
    subjectId: string;
    subjectName: string;
    subjectIcon: string;
    colorHex: string;
    count: number;
    pendingCount: number;
  }>();

  const summary = {
    total: 0,
    newCount: 0,
    notStarted: 0,
    inProgress: 0,
    submitted: 0,
    pendingReview: 0,
    graded: 0,
    returned: 0,
    missed: 0,
  };

  let items = [];
  for (const hw of hwRows) {
    const effectiveVerId = studentAttemptVerByHw.get(hw.id) || hw.published_version_id || null;
    const effectiveVer = effectiveVerId ? versionMap.get(effectiveVerId) ?? null : null;
    const resolved = resolveEffectiveVersionPolicy(hw, effectiveVer);

    if (resolved.availableFrom && Number(resolved.availableFrom) > now) {
      continue;
    }

    const p = progByHw.get(hw.id);
    const isLegacyCompleted = hw.homework_mode === 'LEGACY' && legacyCompletedSet.has(hw.id);
    const studentStatus = isLegacyCompleted && !p
      ? 'GRADED'
      : resolveStudentCardStatus({
          progressStatus: p?.status ?? null,
          reviewStatus: p?.review_status ?? null,
          submittedAt: p?.submitted_at ?? null,
          dueDate: resolved.dueDate,
          dueAt: resolved.dueAt ?? null,
          hwStatus: hw.status || 'PUBLISHED',
          now,
        });

    const visibleGrade = isResultVisibleToStudent({
      resultVisibility: resolved.resultVisibility,
      hwStatus: hw.status || 'PUBLISHED',
      dueDate: resolved.dueDate,
      dueAt: resolved.dueAt ?? null,
      progressStatus: p?.status ?? null,
      reviewStatus: p?.review_status ?? null,
      now,
    });

    summary.total++;
    const isNew = Boolean(hw.published_at && now - Number(hw.published_at) <= 48 * 3600 * 1000 && studentStatus === 'NOT_STARTED');
    if (isNew) summary.newCount++;
    if (studentStatus === 'NOT_STARTED' || studentStatus === 'OPENED') summary.notStarted++;
    else if (studentStatus === 'IN_PROGRESS') summary.inProgress++;
    else if (studentStatus === 'SUBMITTED') summary.submitted++;
    else if (studentStatus === 'PENDING_REVIEW') summary.pendingReview++;
    else if (studentStatus === 'GRADED') summary.graded++;
    else if (studentStatus === 'RETURNED') summary.returned++;
    else if (studentStatus === 'MISSED') summary.missed++;

    const subKey = String(hw.subject_id).toLowerCase();
    const existingSub = subjectCounts.get(subKey) || {
      subjectId: hw.subject_id,
      subjectName: hw.subject_name,
      subjectIcon: hw.subject_icon,
      colorHex: hw.color_hex,
      count: 0,
      pendingCount: 0,
    };
    existingSub.count++;
    if (['NOT_STARTED', 'OPENED', 'IN_PROGRESS', 'RETURNED'].includes(studentStatus)) {
      existingSub.pendingCount++;
    }
    subjectCounts.set(subKey, existingSub);

    const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
    items.push({
      id: hw.id,
      groupId: hw.group_id,
      subjectId: hw.subject_id,
      subjectName: hw.subject_name,
      subjectIcon: hw.subject_icon,
      colorHex: hw.color_hex,
      title: resolved.title,
      details: resolved.details,
      studyDate: hw.study_date,
      dueDate: resolved.dueDate,
      dueAt: dueTs,
      homeworkMode: hw.homework_mode || 'LEGACY',
      kind: resolved.kind,
      hwStatus: hw.status || 'PUBLISHED',
      studentStatus,
      isNew,
      isLate: p?.is_late === 1,
      questionCount: Number(
        hw.question_count || (resolved.snapshotQuestions ? resolved.snapshotQuestions.length : 0)
      ),
      totalPoints: resolved.totalPoints,
      durationMinutes: resolved.durationMinutes,
      maxAttempts: resolved.maxAttempts,
      attemptsUsed: Number(p?.attempts_used ?? 0),
      allowRetry: resolved.allowRetry,
      allowLateSubmission: resolved.allowLateSubmission,
      allowResubmission: resolved.allowResubmission,
      allowMultipleFiles: resolved.allowMultipleFiles,
      resultVisibility: resolved.resultVisibility,
      versionId: effectiveVerId,
      versionNumber: resolved.versionNumber,
      publishedAt: hw.published_at ?? hw.created_at,
      submittedAt: p?.submitted_at ?? null,
      approvedScore: visibleGrade && p?.approved_score != null ? Number(p.approved_score) : null,
      approvedPercentage: visibleGrade && p?.approved_percentage != null ? Number(p.approved_percentage) : null,
      gradeVisible: visibleGrade,
      mediaUrls: resolved.mediaUrls,
    });
  }

  if (subjectFilter) {
    items = items.filter(i => i.subjectId.toLowerCase() === subjectFilter);
  }
  if (statusFilter && statusFilter !== 'ALL') {
    items = items.filter(i => i.studentStatus === statusFilter);
  }
  if (query) {
    items = items.filter(
      i =>
        i.title.toLowerCase().includes(query) ||
        i.subjectName.toLowerCase().includes(query) ||
        (i.details || '').toLowerCase().includes(query)
    );
  }

  if (sortBy === 'published_desc') {
    items.sort((a, b) => Number(b.publishedAt || 0) - Number(a.publishedAt || 0));
  } else if (sortBy === 'due_desc') {
    items.sort((a, b) => String(b.dueDate).localeCompare(String(a.dueDate)));
  } else {
    items.sort((a, b) => String(a.dueDate).localeCompare(String(b.dueDate)));
  }

  return jsonResponse({
    success: true,
    groupId,
    summary,
    availableSubjects: Array.from(subjectCounts.values()),
    homeworks: items,
  });
}

export async function handleGetStudentHomeworkDetailV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT h.*, COALESCE(s.name_ar, h.subject_id) AS subject_name,
            COALESCE(s.icon, '📝') AS subject_icon,
            COALESCE(s.color_hex, '#00E5FF') AS color_hex,
            COALESCE(g.name, h.group_id) AS group_name
     FROM homeworks h
     LEFT JOIN subjects s ON s.id = h.subject_id
     LEFT JOIN groups g ON g.id = h.group_id
     WHERE h.id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();

  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const memberCheck = await verifyActiveStudentMember(user, hw.group_id, env.DB);
  if (memberCheck) return memberCheck;

  const now = Date.now();
  const hwStatusUpper = String(hw.status || '').toUpperCase();
  if (hwStatusUpper !== 'PUBLISHED' && hwStatusUpper !== 'CLOSED') {
    return errorResponse('HOMEWORK_NOT_PUBLISHED', 'هذا الواجب غير متاح للطلبة حالياً.', 403);
  }
  const attempts = (await env.DB.prepare(
    `SELECT id, attempt_number, version_id, status, started_at, expires_at, submitted_at,
            is_late, final_score, max_score, percentage, review_status, grading_status, teacher_feedback
     FROM homework_attempts
     WHERE homework_id = ? AND student_id = ?
     ORDER BY attempt_number DESC`
  ).bind(homeworkId, user.userId).all<any>()).results || [];

  const inProgressAttempt = attempts.find(a => a.status === 'IN_PROGRESS');
  const pinnedAttempt = inProgressAttempt || attempts[0] || null;
  const effectiveVersionId: string | null = pinnedAttempt?.version_id || hw.published_version_id || null;
  const effectiveVer = await loadHomeworkVersionRow(env.DB, effectiveVersionId);
  const publishedVer = effectiveVersionId === hw.published_version_id
    ? effectiveVer
    : await loadHomeworkVersionRow(env.DB, hw.published_version_id);
  const resolved = resolveEffectiveVersionPolicy(hw, effectiveVer);
  const activeVersionNumber = publishedVer?.version_number != null
    ? Number(publishedVer.version_number)
    : (hw.published_version_id ? 1 : null);

  if (resolved.availableFrom && Number(resolved.availableFrom) > now) {
    return errorResponse('HOMEWORK_NOT_AVAILABLE_YET', 'لم يحن موعد بدء إتاحة هذا الواجب بعد.', 403);
  }

  // Record OPENED safely without regressing higher statuses
  await env.DB.prepare(
    `INSERT INTO homework_student_progress (
       homework_id, student_id, group_id, status, opened_at, last_activity_at, max_score, updated_at
     ) VALUES (?, ?, ?, 'OPENED', ?, ?, ?, ?)
     ON CONFLICT(homework_id, student_id) DO UPDATE SET
       opened_at = COALESCE(homework_student_progress.opened_at, excluded.opened_at),
       last_activity_at = excluded.last_activity_at,
       updated_at = excluded.updated_at`
  ).bind(homeworkId, user.userId, hw.group_id, now, now, Number(resolved.totalPoints || 0), now).run();

  const progress = await env.DB.prepare(
    `SELECT * FROM homework_student_progress WHERE homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(homeworkId, user.userId).first<any>();

  const questionCountRow = await env.DB.prepare(
    `SELECT COUNT(*) AS cnt FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)`
  ).bind(homeworkId, effectiveVersionId, effectiveVersionId)
    .first<{ cnt: number }>();

  const attemptVersionNums = new Map<string, number>();
  for (const att of attempts) {
    if (att.version_id && !attemptVersionNums.has(att.version_id)) {
      const vr = att.version_id === effectiveVersionId
        ? effectiveVer
        : await loadHomeworkVersionRow(env.DB, att.version_id);
      if (vr?.version_number != null) {
        attemptVersionNums.set(att.version_id, Number(vr.version_number));
      }
    }
  }

  const handwrittenSubmissions = (await env.DB.prepare(
    `SELECT id, version_id, submission_number, status, student_note, is_late, submitted_at,
            max_score, awarded_score, teacher_feedback, returned_reason, pages_to_retake_json
     FROM homework_handwritten_submissions
     WHERE homework_id = ? AND student_id = ?
     ORDER BY submission_number DESC`
  ).bind(homeworkId, user.userId).all<any>()).results || [];

  const enrichedNotebook = [];
  for (const sub of handwrittenSubmissions) {
    const pages = (await env.DB.prepare(
      `SELECT id, media_id, url, page_order, mime_type, file_size
       FROM homework_submission_media
       WHERE submission_id = ? AND student_id = ?
       ORDER BY page_order ASC`
    ).bind(sub.id, user.userId).all<any>()).results || [];

    const isSubGradedAndVisible =
      sub.status === 'GRADED' &&
      isResultVisibleToStudent({
        resultVisibility: resolved.resultVisibility,
        hwStatus: hw.status,
        dueDate: resolved.dueDate,
        dueAt: resolved.dueAt ?? null,
        progressStatus: progress?.status ?? 'GRADED',
        reviewStatus: progress?.review_status ?? 'APPROVED',
        now,
      });

    enrichedNotebook.push({
      id: sub.id,
      versionId: sub.version_id ?? null,
      versionNumber: sub.version_id ? (attemptVersionNums.get(sub.version_id) ?? resolved.versionNumber) : resolved.versionNumber,
      submissionNumber: Number(sub.submission_number),
      status: sub.status,
      studentNote: sub.student_note ?? null,
      isLate: sub.is_late === 1,
      submittedAt: sub.submitted_at,
      maxScore: sub.max_score,
      awardedScore: isSubGradedAndVisible ? sub.awarded_score : null,
      teacherFeedback: sub.teacher_feedback ?? null,
      returnedReason: sub.returned_reason ?? null,
      pagesToRetake: parseJsonSafe<number[]>(sub.pages_to_retake_json, []),
      pages: pages.map(p => ({
        id: p.id,
        mediaId: p.media_id,
        url: p.url,
        pageOrder: Number(p.page_order),
        mimeType: p.mime_type,
        fileSize: Number(p.file_size || 0),
      })),
    });
  }

  const gradeVisible = isResultVisibleToStudent({
    resultVisibility: resolved.resultVisibility,
    hwStatus: hw.status,
    dueDate: resolved.dueDate,
    dueAt: resolved.dueAt ?? null,
    progressStatus: progress?.status ?? null,
    reviewStatus: progress?.review_status ?? null,
    now,
  });

  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  const isPastDue = dueTs !== null && now > dueTs;
  const isClosed = hw.status === 'CLOSED';
  const canSubmitWindow = !isClosed && (!isPastDue || resolved.allowLateSubmission);

  const submittedAttempts = attempts.filter(a => a.status !== 'IN_PROGRESS');
  const submittedAttemptsCount = submittedAttempts.length;
  const latestFinishedAttempt = submittedAttempts[0] || attempts[0] || null;
  const canUseReturnRetry = Boolean(resolved.allowRetry && latestFinishedAttempt?.status === 'RETURNED');
  const resolvedQuestionCount = Number(
    questionCountRow?.cnt || (resolved.snapshotQuestions ? resolved.snapshotQuestions.length : 0)
  );
  const canStartAttempt =
    resolvedQuestionCount > 0 &&
    canSubmitWindow &&
    (Boolean(inProgressAttempt) ||
      submittedAttemptsCount < Math.max(1, resolved.maxAttempts) ||
      canUseReturnRetry);

  const kind = String(resolved.kind || 'NOTEBOOK').toUpperCase();
  const hasReturnedNotebook = handwrittenSubmissions.some(s => s.status === 'RETURNED');
  const hasSubmittedNotebook = handwrittenSubmissions.length > 0;
  const canSubmitNotebook =
    (kind === 'NOTEBOOK' || kind === 'HYBRID') &&
    canSubmitWindow &&
    (!hasSubmittedNotebook || hasReturnedNotebook || resolved.allowResubmission);

  const showCorrectAnswersAfterClose =
    resolved.showCorrectAnswersAfterClose &&
    (isClosed || isPastDue) &&
    submittedAttemptsCount > 0;

  // NEVER expose answer keys unless homework is closed AND showCorrectAnswersAfterClose is enabled AND student already submitted
  let closedReviewAnswers: unknown[] = [];
  if (showCorrectAnswersAfterClose && attempts[0]) {
    const ansRows = (await env.DB.prepare(
      `SELECT ha.question_id, ha.question_type, ha.original_answer_text, ha.selected_ids_json,
              ha.similarity_score, ha.auto_decision, ha.decision_reason, ha.awarded_score, ha.max_score, ha.review_note,
              ha.matched_alternate_text, ha.matched_keywords_json, ha.achieved_points_json,
              ha.missing_points_json, ha.has_semantic_conflict, ha.is_teacher_locked,
              hq.prompt_text, hqk.explanation_text
       FROM homework_answers ha
       JOIN homework_questions hq ON hq.id = ha.question_id
       LEFT JOIN homework_question_keys hqk ON hqk.question_id = ha.question_id
       WHERE ha.attempt_id = ?
       ORDER BY hq.sort_order ASC`
    ).bind(attempts[0].id).all<any>()).results || [];

    closedReviewAnswers = ansRows.map(a => ({
      questionId: a.question_id,
      questionType: a.question_type,
      promptText: a.prompt_text,
      originalAnswerText: a.original_answer_text ?? null,
      selectedIds: a.selected_ids_json ? JSON.parse(a.selected_ids_json) : [],
      similarityScore: a.similarity_score ?? null,
      decision: a.auto_decision,
      decisionReason: a.decision_reason,
      awardedScore: a.awarded_score,
      maxScore: a.max_score,
      reviewNote: a.review_note ?? null,
      matchedAlternateText: a.matched_alternate_text ?? null,
      matchedKeywords: parseJsonSafe<string[]>(a.matched_keywords_json, []),
      achievedPoints: parseJsonSafe<string[]>(a.achieved_points_json, []),
      missingPoints: parseJsonSafe<string[]>(a.missing_points_json, []),
      hasSemanticConflict: a.has_semantic_conflict === 1,
      isTeacherLocked: a.is_teacher_locked === 1,
      explanationText: a.explanation_text ?? null,
    }));
  }

  return jsonResponse({
    success: true,
    homework: {
      id: hw.id,
      groupId: hw.group_id,
      groupName: hw.group_name,
      subjectId: hw.subject_id,
      subjectName: hw.subject_name,
      subjectIcon: hw.subject_icon,
      colorHex: hw.color_hex,
      title: resolved.title,
      details: resolved.details,
      studyDate: hw.study_date,
      dueDate: resolved.dueDate,
      dueAt: dueTs,
      homeworkMode: hw.homework_mode || 'LEGACY',
      kind,
      status: hw.status,
      durationMinutes: resolved.durationMinutes,
      maxAttempts: resolved.maxAttempts,
      allowRetry: resolved.allowRetry,
      allowLateSubmission: resolved.allowLateSubmission,
      resultVisibility: resolved.resultVisibility,
      showCorrectAnswersAfterClose: resolved.showCorrectAnswersAfterClose,
      allowResubmission: resolved.allowResubmission,
      allowMultipleFiles: resolved.allowMultipleFiles,
      totalPoints: resolved.totalPoints,
      questionCount: resolvedQuestionCount,
      versionId: effectiveVersionId,
      versionNumber: resolved.versionNumber,
      activeVersionId: hw.published_version_id ?? null,
      activeVersionNumber,
      mediaUrls: resolved.mediaUrls,
    },
    progress: {
      status: resolveStudentCardStatus({
        progressStatus: progress?.status ?? null,
        reviewStatus: progress?.review_status ?? null,
        submittedAt: progress?.submitted_at ?? null,
        dueDate: resolved.dueDate,
        dueAt: dueTs,
        hwStatus: hw.status,
        now,
      }),
      openedAt: progress?.opened_at ?? now,
      startedAt: progress?.first_started_at ?? null,
      submittedAt: progress?.submitted_at ?? null,
      attemptsUsed: Number(progress?.attempts_used ?? 0),
      approvedScore: gradeVisible && progress?.approved_score != null ? Number(progress.approved_score) : null,
      approvedPercentage: gradeVisible && progress?.approved_percentage != null ? Number(progress.approved_percentage) : null,
      gradeVisible,
      canStartAttempt,
      canSubmitNotebook,
      hasInProgressAttempt: Boolean(inProgressAttempt),
    },
    attempts: attempts.map(a => ({
      id: a.id,
      versionId: a.version_id ?? null,
      versionNumber: a.version_id ? (attemptVersionNums.get(a.version_id) ?? null) : null,
      attemptNumber: Number(a.attempt_number),
      status: a.status,
      startedAt: a.started_at,
      expiresAt: a.expires_at ?? null,
      submittedAt: a.submitted_at ?? null,
      isLate: a.is_late === 1,
      finalScore: gradeVisible && a.status === 'GRADED' ? a.final_score : null,
      maxScore: a.max_score,
      percentage: gradeVisible && a.status === 'GRADED' ? a.percentage : null,
      reviewStatus: a.review_status,
      gradingStatus: a.grading_status,
      teacherFeedback: a.teacher_feedback ?? null,
    })),
    handwrittenSubmissions: enrichedNotebook,
    closedReviewAnswers,
  });
}

async function buildStudentSanitizedQuestionsPayload(
  db: D1Database,
  homeworkId: string,
  versionId: string | null,
  shufflePlan: AttemptShufflePlan,
  attemptId?: string
): Promise<unknown[]> {
  const qRows = (await db.prepare(
    `SELECT id, sort_order, question_type, prompt_text, prompt_media_url, hint_text, points, is_required, config_json
     FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, versionId, versionId).all<any>()).results || [];

  const qById = new Map(qRows.map(q => [q.id, q]));
  const orderedIds = shufflePlan.questionOrder.filter(id => qById.has(id));
  for (const q of qRows) {
    if (!orderedIds.includes(q.id)) orderedIds.push(q.id);
  }

  let draftMap = new Map<string, any>();
  if (attemptId) {
    const saved = (await db.prepare(
      `SELECT question_id, original_answer_text, selected_ids_json, answer_payload_json
       FROM homework_answers WHERE attempt_id = ?`
    ).bind(attemptId).all<any>()).results || [];
    draftMap = new Map(saved.map(row => [row.question_id, row]));
  }

  const sanitizedQuestions = [];
  for (let idx = 0; idx < orderedIds.length; idx++) {
    const q = qById.get(orderedIds[idx]);
    if (!q) continue;

    // Strictly query ONLY student-safe display columns; NEVER touch homework_question_keys
    const opts = (await db.prepare(
      `SELECT id, option_key, option_text, right_id, right_text, media_url
       FROM homework_question_options
       WHERE question_id = ?
       ORDER BY sort_order ASC`
    ).bind(q.id).all<any>()).results || [];

    const qType = String(q.question_type).toUpperCase();
    const orderEntry = shufflePlan.optionOrders[q.id] || {};
    const optById = new Map(opts.map(o => [o.id, o]));
    let configObj: Record<string, unknown> = {};
    try {
      if (q.config_json) configObj = JSON.parse(q.config_json);
    } catch {}

    let optionsOut: unknown[] = [];
    let leftItemsOut: unknown[] = [];
    let rightItemsOut: unknown[] = [];
    let orderItemsOut: unknown[] = [];

    if (qType === 'MCQ' || qType === 'TRUE_FALSE') {
      const ids = Array.isArray(orderEntry.optionIds) ? orderEntry.optionIds : opts.map(o => o.id);
      optionsOut = ids
        .map(id => optById.get(id))
        .filter(Boolean)
        .map(o => ({
          id: o.id,
          optionKey: o.option_key,
          optionText: o.option_text,
          mediaUrl: o.media_url ?? null,
        }));
    } else if (qType === 'MATCHING') {
      const leftIds = Array.isArray(orderEntry.optionIds) ? orderEntry.optionIds : opts.map(o => o.id);
      leftItemsOut = leftIds
        .map(id => optById.get(id))
        .filter(Boolean)
        .map(o => ({
          id: o.id,
          text: o.option_text,
          mediaUrl: o.media_url ?? null,
        }));

      const rightById = new Map(opts.filter(o => o.right_id).map(o => [o.right_id as string, o]));
      const rightIds = Array.isArray(orderEntry.rightIds)
        ? orderEntry.rightIds
        : opts.filter(o => o.right_id).map(o => o.right_id as string);
      rightItemsOut = rightIds
        .map(rid => rightById.get(rid))
        .filter(Boolean)
        .map(o => ({
          rightId: o.right_id,
          text: o.right_text,
        }));
    } else if (qType === 'ORDERING') {
      const itemIds = Array.isArray(orderEntry.itemIds) ? orderEntry.itemIds : opts.map(o => o.id);
      orderItemsOut = itemIds
        .map(id => optById.get(id))
        .filter(Boolean)
        .map(o => ({
          id: o.id,
          text: o.option_text,
          mediaUrl: o.media_url ?? null,
        }));
    }

    const draft = draftMap.get(q.id);
    sanitizedQuestions.push({
      id: q.id,
      displayOrder: idx + 1,
      questionType: qType,
      promptText: q.prompt_text,
      promptMediaUrl: q.prompt_media_url ?? null,
      hintText: q.hint_text ?? null,
      points: Number(q.points),
      isRequired: q.is_required !== 0,
      multiSelect: Boolean(configObj.multiSelect),
      blankCount: Number(configObj.blankCount || 1),
      options: optionsOut,
      leftItems: leftItemsOut,
      rightItems: rightItemsOut,
      orderItems: orderItemsOut,
      savedDraft: draft
        ? {
            text: draft.original_answer_text ?? null,
            selectedIds: draft.selected_ids_json ? JSON.parse(draft.selected_ids_json) : [],
            payload: draft.answer_payload_json ? JSON.parse(draft.answer_payload_json) : null,
          }
        : null,
    });
  }

  return sanitizedQuestions;
}

export async function handleStartOrResumeAttemptV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const memberCheck = await verifyActiveStudentMember(user, hw.group_id, env.DB);
  if (memberCheck) return memberCheck;

  const now = Date.now();
  if (hw.status === 'CLOSED') {
    return errorResponse('HOMEWORK_CLOSED', 'تم إغلاق هذا الواجب ولا يمكن بدء أو متابعة الحل.', 403);
  }
  if (hw.status !== 'PUBLISHED') {
    return errorResponse('HOMEWORK_NOT_OPEN', 'الواجب غير مفتوح حالياً للحل.', 403);
  }

  // Check if an IN_PROGRESS attempt exists — NEVER re-shuffle a running attempt and KEEP its started version_id!
  const existingInProgress = await env.DB.prepare(
    `SELECT * FROM homework_attempts
     WHERE homework_id = ? AND student_id = ? AND status = 'IN_PROGRESS'
     ORDER BY attempt_number DESC LIMIT 1`
  ).bind(homeworkId, user.userId).first<any>();

  if (existingInProgress) {
    const attVer = await loadHomeworkVersionRow(env.DB, existingInProgress.version_id ?? null);
    const attPolicy = resolveEffectiveVersionPolicy(hw, attVer);
    if (existingInProgress.expires_at != null && now > Number(existingInProgress.expires_at)) {
      const expiredRes = await gradeAndFinalizeAttempt({
        db: env.DB,
        homeworkId,
        attempt: existingInProgress,
        hw,
        resolved: attPolicy,
        user,
        finalizedAt: Number(existingInProgress.expires_at),
        expiredAutoFinalize: true,
      });
      return jsonResponse({
        success: false,
        error: {
          code: 'ATTEMPT_EXPIRED',
          message: 'انتهى الوقت المحدد لهذه المحاولة، وتم إغلاقها وحفظ ما تم إدخاله.',
        },
        expired: true,
        attemptId: existingInProgress.id,
        finalizedAttempt: expiredRes.ok
          ? {
              attemptId: existingInProgress.id,
              status: expiredRes.status,
              reviewStatus: expiredRes.reviewStatus,
              maxScore: expiredRes.maxScoreSum,
            }
          : null,
      }, 403);
    }

    const attDueTs = computeHomeworkDueTs(attPolicy.dueDate, attPolicy.dueAt ?? null);
    if (attDueTs !== null && now > attDueTs && !attPolicy.allowLateSubmission) {
      return errorResponse('HOMEWORK_DEADLINE_PASSED', 'انتهت مهلة تسليم هذا الواجب ولا يسمح بالتسليم المتأخر.', 403);
    }

    const shufflePlan: AttemptShufflePlan = {
      questionOrder: JSON.parse(existingInProgress.question_order_json || '[]'),
      optionOrders: JSON.parse(existingInProgress.option_orders_json || '{}'),
    };
    const questions = await buildStudentSanitizedQuestionsPayload(
      env.DB,
      homeworkId,
      existingInProgress.version_id ?? null,
      shufflePlan,
      existingInProgress.id
    );
    return jsonResponse({
      success: true,
      resumed: true,
      attempt: {
        id: existingInProgress.id,
        homeworkId,
        versionId: existingInProgress.version_id ?? null,
        versionNumber: attPolicy.versionNumber,
        attemptNumber: Number(existingInProgress.attempt_number),
        status: existingInProgress.status,
        startedAt: existingInProgress.started_at,
        expiresAt: existingInProgress.expires_at ?? null,
        maxScore: Number(existingInProgress.max_score || attPolicy.totalPoints || 0),
      },
      questions,
    });
  }

  const activeVersionId: string | null = hw.published_version_id ?? null;
  const activeVer = await loadHomeworkVersionRow(env.DB, activeVersionId);
  const resolved = resolveEffectiveVersionPolicy(hw, activeVer);

  if (resolved.availableFrom && Number(resolved.availableFrom) > now) {
    return errorResponse('HOMEWORK_NOT_AVAILABLE_YET', 'لم يحن وقت بدء هذا الواجب بعد.', 403);
  }

  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  const isPastDue = dueTs !== null && now > dueTs;
  if (isPastDue && !resolved.allowLateSubmission) {
    return errorResponse('HOMEWORK_DEADLINE_PASSED', 'انتهت مهلة تسليم هذا الواجب ولا يسمح بالتسليم المتأخر.', 403);
  }

  const previousAttempts = (await env.DB.prepare(
    `SELECT attempt_number, status FROM homework_attempts
     WHERE homework_id = ? AND student_id = ?
     ORDER BY attempt_number DESC`
  ).bind(homeworkId, user.userId).all<{ attempt_number: number; status: string }>()).results || [];

  const maxAttempts = Math.max(1, resolved.maxAttempts);
  const latestAttempt = previousAttempts[0];
  const canUseReturnRetry = Boolean(resolved.allowRetry && latestAttempt?.status === 'RETURNED');
  if (previousAttempts.length >= maxAttempts && !canUseReturnRetry) {
    return errorResponse('MAX_ATTEMPTS_REACHED', 'تم استنفاد العدد الأقصى للمحاولات المسموح بها لهذا الواجب.', 409);
  }

  const qRows = (await env.DB.prepare(
    `SELECT id, question_type, points FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, activeVersionId, activeVersionId).all<{
    id: string;
    question_type: string;
    points: number;
  }>()).results || [];

  if (qRows.length === 0) {
    return errorResponse('NO_INTERACTIVE_QUESTIONS', 'لا يحتوي هذا الواجب على أسئلة تفاعلية.', 422);
  }

  const shuffleInputs = [];
  for (const q of qRows) {
    const opts = (await env.DB.prepare(
      `SELECT id, right_id FROM homework_question_options WHERE question_id = ? ORDER BY sort_order ASC`
    ).bind(q.id).all<{ id: string; right_id: string | null }>()).results || [];
    shuffleInputs.push({
      id: q.id,
      questionType: q.question_type,
      options: opts.map(o => ({ id: o.id, rightId: o.right_id })),
    });
  }

  const nextAttemptNumber = (previousAttempts[0]?.attempt_number || 0) + 1;
  const attemptId = generateId('att');
  const shufflePlan = await buildAttemptShufflePlan({
    attemptId,
    homeworkId,
    studentId: user.userId,
    attemptNumber: nextAttemptNumber,
    shuffleQuestions: resolved.shuffleQuestions,
    shuffleOptions: resolved.shuffleOptions,
    questions: shuffleInputs,
  });

  const expiresAt = resolved.durationMinutes
    ? now + Number(resolved.durationMinutes) * 60 * 1000
    : null;
  const maxScore = qRows.reduce((acc, q) => acc + Number(q.points || 0), 0);

  await env.DB.prepare(
    `INSERT INTO homework_attempts (
       id, homework_id, version_id, student_id, group_id, attempt_number, status,
       question_order_json, option_orders_json, started_at, expires_at,
       max_score, review_status, grading_status, created_at, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?, ?, ?, ?, 'NOT_REQUIRED', 'PENDING', ?, ?)`
  ).bind(
    attemptId,
    homeworkId,
    activeVersionId,
    user.userId,
    hw.group_id,
    nextAttemptNumber,
    JSON.stringify(shufflePlan.questionOrder),
    JSON.stringify(shufflePlan.optionOrders),
    now,
    expiresAt,
    maxScore,
    now,
    now
  ).run();

  await env.DB.prepare(
    `INSERT INTO homework_student_progress (
       homework_id, student_id, group_id, status, opened_at, first_started_at,
       last_activity_at, max_score, attempts_used, current_attempt_id, updated_at
     ) VALUES (?, ?, ?, 'IN_PROGRESS', ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(homework_id, student_id) DO UPDATE SET
       first_started_at = COALESCE(homework_student_progress.first_started_at, excluded.first_started_at),
       last_activity_at = excluded.last_activity_at,
       status = CASE
         WHEN homework_student_progress.status IN ('NOT_STARTED', 'OPENED', 'RETURNED') THEN 'IN_PROGRESS'
         ELSE homework_student_progress.status
       END,
       current_attempt_id = excluded.current_attempt_id,
       updated_at = excluded.updated_at`
  ).bind(homeworkId, user.userId, hw.group_id, now, now, now, maxScore, previousAttempts.length, attemptId, now).run();

  const questions = await buildStudentSanitizedQuestionsPayload(
    env.DB,
    homeworkId,
    activeVersionId,
    shufflePlan,
    attemptId
  );

  return jsonResponse({
    success: true,
    resumed: false,
    attempt: {
      id: attemptId,
      homeworkId,
      versionId: activeVersionId,
      versionNumber: resolved.versionNumber,
      attemptNumber: nextAttemptNumber,
      status: 'IN_PROGRESS',
      startedAt: now,
      expiresAt,
      maxScore,
    },
    questions,
  }, 201);
}

export async function handleSaveAttemptDraftV2(
  homeworkId: string,
  attemptId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const attempt = await env.DB.prepare(
    `SELECT * FROM homework_attempts WHERE id = ? AND homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(attemptId, homeworkId, user.userId).first<any>();
  if (!attempt) return errorResponse('ATTEMPT_NOT_FOUND', 'المحاولة غير موجودة', 404);

  const memberCheck = await verifyActiveStudentMember(user, attempt.group_id, env.DB);
  if (memberCheck) return memberCheck;

  if (attempt.status !== 'IN_PROGRESS') {
    return errorResponse('ATTEMPT_LOCKED', 'تم تسليم هذه المحاولة بالفعل ولا يمكن تعديلها.', 409);
  }

  const hw = await env.DB.prepare(
    `SELECT * FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();
  if (!hw || hw.status === 'CLOSED' || hw.status === 'ARCHIVED') {
    return errorResponse('HOMEWORK_CLOSED', 'تم إغلاق الواجب أثناء المحاولة ولا يمكن حفظ تعديلات جديدة.', 403);
  }
  const attVer = await loadHomeworkVersionRow(env.DB, attempt.version_id ?? null);
  const resolved = resolveEffectiveVersionPolicy(hw, attVer);
  const nowCheck = Date.now();
  if (attempt.expires_at != null && nowCheck > Number(attempt.expires_at)) {
    const expiredRes = await gradeAndFinalizeAttempt({
      db: env.DB,
      homeworkId,
      attempt,
      hw,
      resolved,
      user,
      finalizedAt: Number(attempt.expires_at),
      expiredAutoFinalize: true,
    });
    return jsonResponse({
      success: false,
      error: {
        code: 'ATTEMPT_EXPIRED',
        message: 'انتهى الوقت المحدد للمحاولة وتم اعتماد المسودات المحفوظة وإغلاق المحاولة.',
      },
      expired: true,
      attemptId,
      finalizedAttempt: expiredRes.ok
        ? {
            attemptId,
            status: expiredRes.status,
            reviewStatus: expiredRes.reviewStatus,
            maxScore: expiredRes.maxScoreSum,
          }
        : null,
    }, 409);
  }

  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  if (dueTs !== null && nowCheck > dueTs && !resolved.allowLateSubmission) {
    return errorResponse('HOMEWORK_DEADLINE_PASSED', 'انتهى موعد التسليم ولا يُسمح بالتعديل المتأخر.', 403);
  }

  let body: { answers?: Array<{ questionId: string; payload: unknown }> } = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة مسودة الإجابات غير صالحة.');
  }

  const now = Date.now();
  const entries = Array.isArray(body.answers) ? body.answers : [];
  for (const item of entries) {
    if (!item?.questionId) continue;
    const q = await env.DB.prepare(
      `SELECT id, question_type, points FROM homework_questions WHERE id = ? AND homework_id = ? LIMIT 1`
    ).bind(item.questionId, homeworkId).first<{ id: string; question_type: string; points: number }>();
    if (!q) continue;

    const pObj = (item.payload && typeof item.payload === 'object' ? item.payload : {}) as Record<string, unknown>;
    const rawText = typeof pObj.text === 'string'
      ? pObj.text
      : Array.isArray(pObj.blanks)
        ? pObj.blanks.join(' | ')
        : null;
    const selectedIds = Array.isArray(pObj.selectedIds) ? pObj.selectedIds.map(String) : null;

    await env.DB.prepare(
      `INSERT INTO homework_answers (
         id, attempt_id, question_id, question_type, original_answer_text,
         selected_ids_json, answer_payload_json, max_score, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(attempt_id, question_id) DO UPDATE SET
         original_answer_text = excluded.original_answer_text,
         selected_ids_json = excluded.selected_ids_json,
         answer_payload_json = excluded.answer_payload_json,
         updated_at = excluded.updated_at`
    ).bind(
      generateId('hwa'),
      attemptId,
      q.id,
      q.question_type,
      rawText,
      selectedIds ? JSON.stringify(selectedIds) : null,
      JSON.stringify(pObj),
      Number(q.points || 0),
      now
    ).run();
  }

  await env.DB.prepare(
    `UPDATE homework_attempts SET last_saved_at = ?, updated_at = ? WHERE id = ?`
  ).bind(now, now, attemptId).run();

  return jsonResponse({ success: true, savedAt: now, savedCount: entries.length });
}

export async function handleSubmitAttemptV2(
  homeworkId: string,
  attemptId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  let body: {
    idempotencyKey?: string;
    answers?: Array<{ questionId: string; payload: unknown }>;
  } = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }

  const idempotencyKey =
    request.headers.get('Idempotency-Key')?.trim() ||
    body.idempotencyKey?.trim() ||
    null;

  if (idempotencyKey) {
    const replayAttempt = await env.DB.prepare(
      `SELECT * FROM homework_attempts
       WHERE homework_id = ? AND student_id = ? AND idempotency_key = ? LIMIT 1`
    ).bind(homeworkId, user.userId, idempotencyKey).first<any>();
    if (replayAttempt && replayAttempt.status !== 'IN_PROGRESS') {
      const hwReplay = await env.DB.prepare(
        `SELECT status, due_date, due_at, result_visibility FROM homeworks WHERE id = ? LIMIT 1`
      ).bind(homeworkId).first<any>();
      const visible = hwReplay
        ? isResultVisibleToStudent({
            resultVisibility: hwReplay.result_visibility,
            hwStatus: hwReplay.status,
            dueDate: hwReplay.due_date,
            dueAt: hwReplay.due_at ?? null,
            progressStatus: replayAttempt.status,
            reviewStatus: replayAttempt.review_status,
            now: Date.now(),
          })
        : false;
      return jsonResponse({
        success: true,
        idempotentReplay: true,
        attemptId: replayAttempt.id,
        status: replayAttempt.status,
        reviewStatus: replayAttempt.review_status,
        gradeVisible: visible,
        finalScore: visible ? replayAttempt.final_score : null,
        maxScore: replayAttempt.max_score,
        percentage: visible ? replayAttempt.percentage : null,
        message: 'تم تأكيد التسليم مسبقاً.',
      });
    }
  }

  const attempt = await env.DB.prepare(
    `SELECT * FROM homework_attempts WHERE id = ? AND homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(attemptId, homeworkId, user.userId).first<any>();
  if (!attempt) return errorResponse('ATTEMPT_NOT_FOUND', 'المحاولة غير موجودة', 404);

  const memberCheck = await verifyActiveStudentMember(user, attempt.group_id, env.DB);
  if (memberCheck) return memberCheck;

  if (attempt.status !== 'IN_PROGRESS') {
    return errorResponse('ATTEMPT_ALREADY_SUBMITTED', 'تم تسليم هذه المحاولة بالفعل.', 409);
  }

  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const attVer = await loadHomeworkVersionRow(env.DB, attempt.version_id ?? null);
  const resolved = resolveEffectiveVersionPolicy(hw, attVer);

  const now = Date.now();
  if (hw.status === 'CLOSED' || hw.status === 'ARCHIVED' || hw.status === 'DRAFT') {
    return errorResponse(
      'HOMEWORK_CLOSED',
      'تم إغلاق الواجب أثناء فتح المحاولة ولا يقبل تسليمات جديدة، تم حفظ مسودتك المحلية.',
      403
    );
  }
  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  const isLate = dueTs !== null && now > dueTs;
  if (isLate && !resolved.allowLateSubmission) {
    return errorResponse('HOMEWORK_DEADLINE_PASSED', 'انتهى موعد التسليم ولا يُسمح بالتسليم المتأخر.', 403);
  }

  const questions = (await env.DB.prepare(
    `SELECT id, question_type, points, config_json
     FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, attempt.version_id ?? null, attempt.version_id ?? null)
    .all<StoredQuestionRecord>()).results || [];

  const draftRows = (await env.DB.prepare(
    `SELECT question_id, answer_payload_json FROM homework_answers WHERE attempt_id = ?`
  ).bind(attemptId).all<{ question_id: string; answer_payload_json: string | null }>()).results || [];
  const answerPayloadByQ = new Map<string, unknown>();
  for (const d of draftRows) {
    if (d.answer_payload_json) {
      try {
        answerPayloadByQ.set(d.question_id, JSON.parse(d.answer_payload_json));
      } catch {}
    }
  }
  for (const incoming of Array.isArray(body.answers) ? body.answers : []) {
    if (incoming?.questionId) {
      answerPayloadByQ.set(incoming.questionId, incoming.payload);
    }
  }

  let autoScoreSum = 0;
  let maxScoreSum = 0;
  let anyNeedsReview = false;

  for (const q of questions) {
    maxScoreSum += Number(q.points || 0);
    const opts = (await env.DB.prepare(
      `SELECT id, question_id, option_key, option_text, right_id, right_text, sort_order
       FROM homework_question_options WHERE question_id = ? ORDER BY sort_order ASC`
    ).bind(q.id).all<StoredOptionRecord>()).results || [];

    const keyRow = await env.DB.prepare(
      `SELECT answer_mode, key_json, rubric_points_json, accepted_alternates_json
       FROM homework_question_keys WHERE question_id = ? LIMIT 1`
    ).bind(q.id).first<{
      answer_mode: string;
      key_json: string;
      rubric_points_json: string | null;
      accepted_alternates_json: string | null;
    }>();

    const storedKey: StoredQuestionKey | null = keyRow
      ? {
          answerMode: keyRow.answer_mode,
          keyJson: keyRow.key_json,
          rubricPointsJson: keyRow.rubric_points_json,
          acceptedAlternatesJson: keyRow.accepted_alternates_json,
        }
      : null;

    const graded = gradeQuestionAnswer(q, opts, storedKey, answerPayloadByQ.get(q.id) ?? null);
    autoScoreSum += graded.awardedScore;
    if (graded.needsReview) anyNeedsReview = true;

    await env.DB.prepare(
      `INSERT INTO homework_answers (
         id, attempt_id, question_id, question_type, original_answer_text,
         normalized_answer_text, selected_ids_json, answer_payload_json,
         similarity_score, auto_decision, decision_reason, auto_score,
         awarded_score, max_score, needs_review,
         matched_alternate_text, matched_keywords_json, achieved_points_json,
         missing_points_json, has_semantic_conflict, is_teacher_locked, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
       ON CONFLICT(attempt_id, question_id) DO UPDATE SET
         original_answer_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.original_answer_text ELSE excluded.original_answer_text END,
         normalized_answer_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.normalized_answer_text ELSE excluded.normalized_answer_text END,
         selected_ids_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.selected_ids_json ELSE excluded.selected_ids_json END,
         answer_payload_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.answer_payload_json ELSE excluded.answer_payload_json END,
         similarity_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.similarity_score ELSE excluded.similarity_score END,
         auto_decision = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.auto_decision ELSE excluded.auto_decision END,
         decision_reason = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.decision_reason ELSE excluded.decision_reason END,
         auto_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.auto_score ELSE excluded.auto_score END,
         awarded_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.awarded_score ELSE excluded.awarded_score END,
         max_score = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.max_score ELSE excluded.max_score END,
         needs_review = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.needs_review ELSE excluded.needs_review END,
         matched_alternate_text = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.matched_alternate_text ELSE excluded.matched_alternate_text END,
         matched_keywords_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.matched_keywords_json ELSE excluded.matched_keywords_json END,
         achieved_points_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.achieved_points_json ELSE excluded.achieved_points_json END,
         missing_points_json = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.missing_points_json ELSE excluded.missing_points_json END,
         has_semantic_conflict = CASE WHEN homework_answers.is_teacher_locked = 1 THEN homework_answers.has_semantic_conflict ELSE excluded.has_semantic_conflict END,
         updated_at = excluded.updated_at`
    ).bind(
      generateId('hwa'),
      attemptId,
      q.id,
      q.question_type,
      graded.originalAnswerText,
      graded.normalizedAnswerText,
      graded.selectedIds ? JSON.stringify(graded.selectedIds) : null,
      JSON.stringify(graded.answerPayload),
      graded.similarityScore,
      graded.decision,
      graded.decisionReason,
      graded.autoScore,
      graded.awardedScore,
      graded.maxScore,
      graded.needsReview ? 1 : 0,
      graded.matchedAlternateText ?? null,
      JSON.stringify(graded.matchedKeywords || []),
      JSON.stringify(graded.achievedPoints || []),
      JSON.stringify(graded.missingPoints || []),
      graded.hasSemanticConflict ? 1 : 0,
      now
    ).run();
  }

  autoScoreSum = Number(autoScoreSum.toFixed(2));
  maxScoreSum = Number(maxScoreSum.toFixed(2));
  const pct = maxScoreSum > 0 ? Number(((autoScoreSum / maxScoreSum) * 100).toFixed(1)) : 0;

  const isHybridNeedingNotebook = String(resolved.kind).toUpperCase() === 'HYBRID';
  const resultVisibility = String(resolved.resultVisibility || 'AFTER_REVIEW').toUpperCase();
  const awaitsTeacherApproval = anyNeedsReview || isHybridNeedingNotebook || resultVisibility === 'AFTER_REVIEW';

  const attemptStatus = awaitsTeacherApproval ? 'NEEDS_REVIEW' : 'GRADED';
  const reviewStatus = awaitsTeacherApproval ? 'PENDING_REVIEW' : 'APPROVED';
  const gradingStatus = anyNeedsReview ? 'NEEDS_REVIEW' : 'AUTO_GRADED';

  await env.DB.prepare(
    `UPDATE homework_attempts
     SET status = ?, submitted_at = ?, is_late = ?, auto_score = ?,
         final_score = ?, max_score = ?, percentage = ?,
         review_status = ?, grading_status = ?,
         idempotency_key = COALESCE(?, idempotency_key), updated_at = ?
     WHERE id = ?`
  ).bind(
    attemptStatus,
    now,
    isLate ? 1 : 0,
    autoScoreSum,
    awaitsTeacherApproval ? null : autoScoreSum,
    maxScoreSum,
    awaitsTeacherApproval ? null : pct,
    reviewStatus,
    gradingStatus,
    idempotencyKey,
    now,
    attemptId
  ).run();

  const progressStatus = awaitsTeacherApproval ? 'NEEDS_REVIEW' : 'GRADED';
  const approvedScoreForProgress = awaitsTeacherApproval ? null : autoScoreSum;
  const approvedPctForProgress = awaitsTeacherApproval ? null : pct;
  const approvedAtForProgress = awaitsTeacherApproval ? null : now;

  await env.DB.prepare(
    `INSERT INTO homework_student_progress (
       homework_id, student_id, group_id, status, opened_at, first_started_at,
       last_activity_at, submitted_at, approved_at, approved_score, max_score,
       approved_percentage, is_late, attempts_used, review_status, current_attempt_id, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(homework_id, student_id) DO UPDATE SET
       last_activity_at = excluded.last_activity_at,
       submitted_at = excluded.submitted_at,
       status = excluded.status,
       approved_at = COALESCE(excluded.approved_at, homework_student_progress.approved_at),
       approved_score = excluded.approved_score,
       max_score = excluded.max_score,
       approved_percentage = excluded.approved_percentage,
       is_late = excluded.is_late,
       attempts_used = homework_student_progress.attempts_used + 1,
       review_status = excluded.review_status,
       current_attempt_id = excluded.current_attempt_id,
       updated_at = excluded.updated_at`
  ).bind(
    homeworkId,
    user.userId,
    hw.group_id,
    progressStatus,
    attempt.started_at,
    attempt.started_at,
    now,
    now,
    approvedAtForProgress,
    approvedScoreForProgress,
    maxScoreSum,
    approvedPctForProgress,
    isLate ? 1 : 0,
    Number(attempt.attempt_number),
    reviewStatus,
    attemptId,
    now
  ).run();

  const gradeVisible = isResultVisibleToStudent({
    resultVisibility,
    hwStatus: hw.status,
    dueDate: resolved.dueDate,
    dueAt: resolved.dueAt ?? null,
    progressStatus,
    reviewStatus,
    now,
  });

  return jsonResponse({
    success: true,
    attemptId,
    versionId: attempt.version_id ?? null,
    versionNumber: resolved.versionNumber,
    status: attemptStatus,
    reviewStatus,
    isLate,
    gradeVisible,
    finalScore: gradeVisible ? autoScoreSum : null,
    maxScore: maxScoreSum,
    percentage: gradeVisible ? pct : null,
    message: gradeVisible
      ? 'تم تسليم الواجب واعتماد النتيجة بنجاح.'
      : awaitsTeacherApproval
        ? 'تم تسليم إجاباتك بنجاح وهي بانتظار مراجعة المعلم.'
        : 'تم تسليم إجاباتك بنجاح وستظهر النتيجة بعد إغلاق الواجب.',
  });
}

export async function handleSubmitHandwrittenNotebookV2(
  homeworkId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const memberCheck = await verifyActiveStudentMember(user, hw.group_id, env.DB);
  if (memberCheck) return memberCheck;

  let body: {
    mediaUrls?: string[];
    studentNote?: string;
    attemptId?: string | null;
    idempotencyKey?: string;
  } = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة بيانات التسليم غير صالحة.');
  }

  const idempotencyKey =
    request.headers.get('Idempotency-Key')?.trim() ||
    body.idempotencyKey?.trim() ||
    null;

  if (idempotencyKey) {
    const existingSub = await env.DB.prepare(
      `SELECT id, status, submitted_at, is_late FROM homework_handwritten_submissions
       WHERE homework_id = ? AND student_id = ? AND idempotency_key = ? LIMIT 1`
    ).bind(homeworkId, user.userId, idempotencyKey).first<any>();
    if (existingSub) {
      return jsonResponse({
        success: true,
        idempotentReplay: true,
        submissionId: existingSub.id,
        status: existingSub.status,
        submittedAt: existingSub.submitted_at,
        isLate: existingSub.is_late === 1,
        awardedScore: null,
        message: 'تم تأكيد استلام صور الدفتر مسبقاً وهي بانتظار مراجعة المعلم.',
      });
    }
  }

  const activeVer = await loadHomeworkVersionRow(env.DB, hw.published_version_id ?? null);
  const resolved = resolveEffectiveVersionPolicy(hw, activeVer);

  const now = Date.now();
  if (hw.status === 'CLOSED' || hw.status === 'ARCHIVED' || hw.status === 'DRAFT') {
    return errorResponse('HOMEWORK_CLOSED', 'تم إغلاق الواجب ولا يمكن رفع تسليمات جديدة.', 403);
  }
  const dueTs = computeHomeworkDueTs(resolved.dueDate, resolved.dueAt ?? null);
  const isLate = dueTs !== null && now > dueTs;
  if (isLate && !resolved.allowLateSubmission) {
    return errorResponse('HOMEWORK_DEADLINE_PASSED', 'انتهى موعد التسليم ولا يُسمح بالتسليم المتأخر.', 403);
  }

  const mediaUrls = Array.isArray(body.mediaUrls)
    ? body.mediaUrls.map(u => String(u).trim()).filter(Boolean)
    : [];

  if (mediaUrls.length === 0 || mediaUrls.length > 20) {
    return errorResponse('INVALID_MEDIA', 'يرجى إرفاق صورة واحدة على الأقل (وبحد أقصى 20 صورة).', 422);
  }
  if (!resolved.allowMultipleFiles && mediaUrls.length > 1) {
    return errorResponse('MULTIPLE_FILES_DISABLED', 'هذا الواجب يسمح برفع ملف أو صورة واحدة فقط.', 422);
  }

  for (const rawUrl of mediaUrls) {
    const lower = rawUrl.toLowerCase();
    if (
      lower.startsWith('file://') ||
      lower.startsWith('content://') ||
      lower.startsWith('data:') ||
      lower.startsWith('/storage/') ||
      lower.startsWith('/sdcard/')
    ) {
      return errorResponse(
        'INVALID_MEDIA_URI',
        'لا يُسمح بتسليم مسار ملف محلي من الجهاز؛ يجب رفع الصورة إلى الخادم أولاً.',
        422
      );
    }
  }

  // Prevent duplicate pages within the same notebook submission
  if (new Set(mediaUrls).size !== mediaUrls.length) {
    return errorResponse(
      'DUPLICATE_SUBMISSION_PAGES',
      'تم اكتشاف صفحات مكررة في نفس التسليم؛ يرجى إرفاق كل صفحة مرة واحدة فقط.',
      422
    );
  }

  const mediaValidation = await validateMediaAttachmentAccess(user, mediaUrls, env.DB);
  if (mediaValidation) return mediaValidation;

  const existingProg = await env.DB.prepare(
    `SELECT status FROM homework_student_progress WHERE homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(homeworkId, user.userId).first<{ status: string }>();
  const existingCountRow = await env.DB.prepare(
    `SELECT COALESCE(MAX(submission_number), 0) AS max_num FROM homework_handwritten_submissions
     WHERE homework_id = ? AND student_id = ?`
  ).bind(homeworkId, user.userId).first<{ max_num: number }>();

  const hasPrevious = Number(existingCountRow?.max_num || 0) > 0;
  const isReturned = existingProg?.status === 'RETURNED';
  if (hasPrevious && !isReturned && !resolved.allowResubmission) {
    return errorResponse('RESUBMISSION_DISABLED', 'تم تسليم هذا الواجب مسبقاً ولا يسمح بإعادة التسليم إلا إذا أعاده المعلم.', 409);
  }

  const submissionId = generateId('hsub');
  const nextSubNum = Number(existingCountRow?.max_num || 0) + 1;
  const seenChecksums = new Set<string>();
  const resolvedPageMeta: Array<{
    rawUrl: string;
    mediaId: string;
    mimeType: string;
    fileSize: number;
    checksum: string | null;
  }> = [];

  for (let idx = 0; idx < mediaUrls.length; idx++) {
    const rawUrl = mediaUrls[idx];
    const internalId = extractInternalMediaId(rawUrl);
    const mediaId = internalId || `ext_${submissionId}_${idx + 1}`;
    let mimeType = 'image/jpeg';
    let fileSize = 0;
    let checksum: string | null = null;
    if (internalId) {
      const blobMeta = await env.DB.prepare(
        `SELECT mime_type, file_size, checksum FROM media_blobs WHERE id = ? LIMIT 1`
      ).bind(internalId).first<{ mime_type: string; file_size: number; checksum: string | null }>();
      if (blobMeta) {
        mimeType = blobMeta.mime_type || mimeType;
        fileSize = Number(blobMeta.file_size || 0);
        checksum = blobMeta.checksum ?? null;
      }
    }
    if (checksum) {
      if (seenChecksums.has(checksum)) {
        return errorResponse(
          'DUPLICATE_SUBMISSION_PAGES',
          'تم اكتشاف صوراً متطابقة تماماً (نفس البصمة) في نفس التسليم.',
          422
        );
      }
      seenChecksums.add(checksum);
    }
    resolvedPageMeta.push({ rawUrl, mediaId, mimeType, fileSize, checksum });
  }

  let validatedAttemptId: string | null = null;
  if (body.attemptId !== undefined && body.attemptId !== null) {
    if (typeof body.attemptId !== 'string') {
      return errorResponse('INVALID_ATTEMPT_ID', 'معرّف المحاولة غير صالح.', 422);
    }
    const candidateAttemptId = body.attemptId.trim();
    if (candidateAttemptId) {
      const attemptRow = await env.DB.prepare(
        `SELECT id, homework_id, version_id, student_id, status
         FROM homework_attempts
         WHERE id = ? LIMIT 1`
      ).bind(candidateAttemptId).first<{
        id: string;
        homework_id: string;
        version_id: string | null;
        student_id: string;
        status: string;
      }>();
      if (!attemptRow || attemptRow.homework_id !== homeworkId || attemptRow.student_id !== user.userId) {
        return errorResponse('ATTEMPT_NOT_FOUND', 'المحاولة المرتبطة بالتسليم غير موجودة أو لا تخص هذا الطالب والواجب.', 404);
      }
      if (attemptRow.version_id && resolved.versionId && attemptRow.version_id !== resolved.versionId) {
        return errorResponse('ATTEMPT_VERSION_MISMATCH', 'المحاولة المحددة تتبع إصداراً مختلفاً من الواجب.', 422);
      }
      if (['DRAFT', 'ARCHIVED'].includes(String(attemptRow.status || '').toUpperCase())) {
        return errorResponse('INVALID_ATTEMPT_STATUS', 'حالة المحاولة المحددة غير صالحة لربط تسليم الدفتر.', 422);
      }
      validatedAttemptId = attemptRow.id;
    }
  }

  const effectiveMaxScore = Number(resolved.totalPoints > 0 ? resolved.totalPoints : 10);

  // Notebook submissions NEVER assign an automatic score! awarded_score stays NULL until teacher reviews.
  const stmts: D1PreparedStatement[] = [
    env.DB.prepare(
      `INSERT INTO homework_handwritten_submissions (
         id, homework_id, version_id, student_id, group_id, attempt_id,
         submission_number, status, student_note, is_late, submitted_at,
         max_score, awarded_score, idempotency_key, created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, 'SUBMITTED', ?, ?, ?, ?, NULL, ?, ?, ?)`
    ).bind(
      submissionId,
      homeworkId,
      resolved.versionId,
      user.userId,
      hw.group_id,
      validatedAttemptId,
      nextSubNum,
      body.studentNote?.trim() || null,
      isLate ? 1 : 0,
      now,
      effectiveMaxScore,
      idempotencyKey,
      now,
      now
    ),
  ];

  for (let idx = 0; idx < resolvedPageMeta.length; idx++) {
    const pm = resolvedPageMeta[idx];
    stmts.push(
      env.DB.prepare(
        `INSERT INTO homework_submission_media (
           id, submission_id, homework_id, student_id, group_id, media_id,
           url, page_order, mime_type, file_size, checksum, created_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        generateId('hsmed'),
        submissionId,
        homeworkId,
        user.userId,
        hw.group_id,
        pm.mediaId,
        pm.rawUrl,
        idx + 1,
        pm.mimeType,
        pm.fileSize,
        pm.checksum,
        now
      )
    );
  }

  stmts.push(
    env.DB.prepare(
      `INSERT INTO homework_student_progress (
         homework_id, student_id, group_id, status, opened_at, first_started_at,
         last_activity_at, submitted_at, approved_at, approved_score, max_score,
         approved_percentage, is_late, attempts_used, review_status, latest_submission_id, updated_at
       ) VALUES (?, ?, ?, 'SUBMITTED', ?, ?, ?, ?, NULL, NULL, ?, NULL, ?, 1, 'PENDING_REVIEW', ?, ?)
       ON CONFLICT(homework_id, student_id) DO UPDATE SET
         last_activity_at = excluded.last_activity_at,
         submitted_at = excluded.submitted_at,
         status = 'SUBMITTED',
         approved_at = NULL,
         approved_score = NULL,
         max_score = excluded.max_score,
         approved_percentage = NULL,
         is_late = excluded.is_late,
         review_status = 'PENDING_REVIEW',
         latest_submission_id = excluded.latest_submission_id,
         updated_at = excluded.updated_at`
    ).bind(
      homeworkId,
      user.userId,
      hw.group_id,
      now,
      now,
      now,
      now,
      effectiveMaxScore,
      isLate ? 1 : 0,
      submissionId,
      now
    )
  );

  if (typeof env.DB.batch === 'function') {
    await env.DB.batch(stmts);
  } else {
    for (const st of stmts) await st.run();
  }

  return jsonResponse({
    success: true,
    submissionId,
    submissionNumber: nextSubNum,
    pagesCount: mediaUrls.length,
    status: 'SUBMITTED',
    isLate,
    submittedAt: now,
    awardedScore: null,
    message: 'تم رفع صور حلك في الدفتر بنجاح وهي الآن بانتظار مراجعة وتقييم المعلم.',
  }, 201);
}

export async function handleCheckSubmissionMediaAccess(
  cleanMediaId: string,
  user: UserContext,
  db: D1Database
): Promise<{ isSubmissionMedia: boolean; allowed: boolean }> {
  const row = await db.prepare(
    `SELECT hsm.student_id, hsm.group_id, h.subject_id
     FROM homework_submission_media hsm
     JOIN homeworks h ON h.id = hsm.homework_id
     WHERE hsm.media_id = ?
     LIMIT 1`
  ).bind(cleanMediaId).first<{
    student_id: string;
    group_id: string;
    subject_id: string;
  }>();

  if (!row) return { isSubmissionMedia: false, allowed: false };

  const liveUser = await isLiveActiveUser(user.userId, db);
  if (!liveUser.ok) return { isSubmissionMedia: true, allowed: false };

  if (liveUser.role === Role.ADMIN || liveUser.role === Role.SYSTEM_OWNER) {
    return { isSubmissionMedia: true, allowed: true };
  }

  if (row.student_id === user.userId) {
    return { isSubmissionMedia: true, allowed: true };
  }

  // Only the live assigned teacher of that (group_id, subject_id) may view the student's notebook media
  if (liveUser.role === Role.TEACHER) {
    const teacherAuth = await authorizeTeacherForSubject(user, row.group_id, row.subject_id, db);
    return { isSubmissionMedia: true, allowed: teacherAuth.authorized };
  }

  return { isSubmissionMedia: true, allowed: false };
}
