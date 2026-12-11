import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role } from '../lib/roles';
import { isValidIsoDate } from '../lib/validation';
import { validateMediaAttachmentAccess } from './media';
import {
  ALL_QUESTION_TYPES,
  HOMEWORK_KINDS,
  RESULT_VISIBILITY_MODES,
  authorizeTeacherForSubject,
  getAllowedQuestionTypesForSubject,
  getTeacherAssignments,
  isLiveActiveUser,
  isQuestionTypeAllowedForSubject,
} from './homeworkAuth';
import { dispatchHomeworkNotifications } from './notifications';
import {
  GradingThresholds,
  classifyGradeTier,
  loadGradingThresholds,
  resolveStudentRosterStatus,
} from './homeworkAnalytics';

export interface QuestionOptionInput {
  id?: string;
  optionKey?: string;
  optionText?: string;
  rightId?: string;
  rightText?: string;
  sortOrder?: number;
  mediaUrl?: string | null;
  isCorrect?: boolean;
}

export interface QuestionInput {
  id?: string;
  sortOrder?: number;
  questionType?: string;
  promptText?: string;
  promptMediaUrl?: string | null;
  hintText?: string | null;
  points?: number;
  isRequired?: boolean;
  config?: Record<string, unknown>;
  options?: QuestionOptionInput[];
  answerKey?: {
    answerMode?: string;
    key?: Record<string, unknown>;
    rubricPoints?: Array<{ text: string; alternates?: string[]; weight?: number }>;
    acceptedAlternates?: string[];
    explanationText?: string | null;
  };
}

function parseJsonSafe<T>(raw: unknown, fallback: T): T {
  if (typeof raw !== 'string' || !raw.trim()) return fallback;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

export async function validateAndPersistQuestions(params: {
  db: D1Database;
  user: UserContext;
  homeworkId: string;
  versionId: string;
  subjectId: string;
  questions: QuestionInput[];
  replaceExistingInDraft: boolean;
  deleteScopeVersionId?: string | null;
}): Promise<{ ok: true; totalPoints: number; snapshotQuestions: unknown[] } | { ok: false; response: Response }> {
  const {
    db,
    user,
    homeworkId,
    versionId,
    subjectId,
    questions,
    replaceExistingInDraft,
    deleteScopeVersionId,
  } = params;
  const now = Date.now();

  if (questions.length > 100) {
    return {
      ok: false,
      response: errorResponse('TOO_MANY_QUESTIONS', 'الحد الأقصى للأسئلة في الواجب الواحد هو 100 سؤال.'),
    };
  }

  const promptMediaUrls: string[] = [];
  for (let i = 0; i < questions.length; i++) {
    const q = questions[i];
    const qType = (q.questionType || '').trim().toUpperCase();
    if (!ALL_QUESTION_TYPES.has(qType)) {
      return {
        ok: false,
        response: errorResponse('INVALID_QUESTION_TYPE', `نوع السؤال غير مدعوم (${q.questionType || ''}).`, 422),
      };
    }
    if (!isQuestionTypeAllowedForSubject(qType, subjectId)) {
      return {
        ok: false,
        response: errorResponse(
          'QUESTION_TYPE_NOT_ALLOWED_FOR_SUBJECT',
          `نوع السؤال (${qType}) غير مسموح لمادة (${subjectId}). الأنواع المتاحة: ${getAllowedQuestionTypesForSubject(subjectId).join(', ')}`,
          422
        ),
      };
    }
    if (!q.promptText || !q.promptText.trim()) {
      return {
        ok: false,
        response: errorResponse('INVALID_QUESTION_PROMPT', `نص السؤال رقم ${i + 1} مطلوب.`, 422),
      };
    }
    const pts = Number(q.points ?? 1);
    if (!Number.isFinite(pts) || pts <= 0 || pts > 1000) {
      return {
        ok: false,
        response: errorResponse('INVALID_QUESTION_POINTS', `درجة السؤال رقم ${i + 1} يجب أن تكون موجبة.`, 422),
      };
    }
    if (q.promptMediaUrl && q.promptMediaUrl.trim()) {
      promptMediaUrls.push(q.promptMediaUrl.trim());
    }
    for (const opt of q.options || []) {
      if (opt.mediaUrl && opt.mediaUrl.trim()) {
        promptMediaUrls.push(opt.mediaUrl.trim());
      }
    }
  }

  if (promptMediaUrls.length > 0) {
    const mediaCheck = await validateMediaAttachmentAccess(user, promptMediaUrls, db);
    if (mediaCheck) return { ok: false, response: mediaCheck };
  }

  if (replaceExistingInDraft) {
    if (deleteScopeVersionId) {
      await db
        .prepare(`DELETE FROM homework_questions WHERE homework_id = ? AND version_id = ?`)
        .bind(homeworkId, deleteScopeVersionId)
        .run();
    } else {
      await db.prepare(`DELETE FROM homework_questions WHERE homework_id = ?`).bind(homeworkId).run();
    }
  }

  const stmts: D1PreparedStatement[] = [];
  let totalPoints = 0;
  const snapshotQuestions: unknown[] = [];

  for (let idx = 0; idx < questions.length; idx++) {
    const q = questions[idx];
    const qType = (q.questionType || '').trim().toUpperCase();
    // Always mint fresh question/option IDs when scoping to a distinct version so older published snapshots are untouched
    const preserveIds = replaceExistingInDraft && !deleteScopeVersionId;
    const questionId = preserveIds && q.id?.trim() ? q.id.trim() : generateId('hwq');
    const sortOrder = q.sortOrder ?? idx + 1;
    const points = Number(q.points ?? 1);
    totalPoints += points;
    const configObj = q.config || {};
    const configJson = JSON.stringify(configObj);
    const promptMediaUrl = q.promptMediaUrl?.trim() || null;
    const hintText = q.hintText?.trim() || null;

    stmts.push(
      db.prepare(
        `INSERT INTO homework_questions (
           id, homework_id, version_id, sort_order, question_type, prompt_text,
           prompt_media_url, hint_text, points, is_required, config_json, created_at, updated_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        questionId,
        homeworkId,
        versionId,
        sortOrder,
        qType,
        q.promptText!.trim(),
        promptMediaUrl,
        hintText,
        points,
        q.isRequired === false ? 0 : 1,
        configJson,
        now,
        now
      )
    );

    const rawOptions = Array.isArray(q.options) ? q.options : [];
    const preparedOptions: Array<{
      id: string;
      optionKey: string;
      optionText: string;
      rightId: string | null;
      rightText: string | null;
      sortOrder: number;
      mediaUrl: string | null;
      isCorrect?: boolean;
    }> = [];

    for (let optIdx = 0; optIdx < rawOptions.length; optIdx++) {
      const opt = rawOptions[optIdx];
      const optId = preserveIds && opt.id?.trim() ? opt.id.trim() : generateId('hwopt');
      const optKey = opt.optionKey?.trim() || `opt_${optIdx + 1}`;
      const optText = (opt.optionText || '').trim();
      const rightText = opt.rightText?.trim() || null;
      const rightId = qType === 'MATCHING'
        ? (preserveIds && opt.rightId?.trim() ? opt.rightId.trim() : generateId('hwr'))
        : null;
      const optSortOrder = opt.sortOrder ?? optIdx + 1;
      const optMediaUrl = opt.mediaUrl?.trim() || null;

      preparedOptions.push({
        id: optId,
        optionKey: optKey,
        optionText: optText,
        rightId,
        rightText,
        sortOrder: optSortOrder,
        mediaUrl: optMediaUrl,
        isCorrect: opt.isCorrect,
      });

      stmts.push(
        db.prepare(
          `INSERT INTO homework_question_options (
             id, question_id, option_key, option_text, right_id, right_text, sort_order, media_url
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
        ).bind(optId, questionId, optKey, optText, rightId, rightText, optSortOrder, optMediaUrl)
      );
    }

    const incomingKey = { ...(q.answerKey?.key || {}) } as Record<string, unknown>;
    if (qType === 'MCQ' || qType === 'TRUE_FALSE') {
      const flaggedCorrect = preparedOptions.filter(o => o.isCorrect === true).map(o => o.id);
      if (flaggedCorrect.length > 0) {
        incomingKey.correctOptionIds = flaggedCorrect;
      } else if (Array.isArray(incomingKey.correctOptionKeys)) {
        const keySet = new Set(incomingKey.correctOptionKeys.map(String));
        incomingKey.correctOptionIds = preparedOptions
          .filter(o => keySet.has(o.optionKey) || keySet.has(o.id))
          .map(o => o.id);
      } else if (typeof incomingKey.correctOptionId === 'string') {
        const mapped = preparedOptions.find(
          o => o.id === incomingKey.correctOptionId || o.optionKey === incomingKey.correctOptionId
        );
        incomingKey.correctOptionIds = [mapped ? mapped.id : String(incomingKey.correctOptionId)];
      }
    } else if (qType === 'MATCHING') {
      incomingKey.pairs = Object.fromEntries(
        preparedOptions.filter(o => o.rightId).map(o => [o.id, o.rightId as string])
      );
    } else if (qType === 'ORDERING') {
      incomingKey.correctOrderIds = [...preparedOptions]
        .sort((a, b) => a.sortOrder - b.sortOrder)
        .map(o => o.id);
    }

    const answerMode = q.answerKey?.answerMode || qType;
    const rubricPoints = q.answerKey?.rubricPoints ?? null;
    const acceptedAlternates = q.answerKey?.acceptedAlternates ?? null;
    const explanationText = q.answerKey?.explanationText?.trim() || null;

    stmts.push(
      db.prepare(
        `INSERT INTO homework_question_keys (
           id, question_id, answer_mode, key_json, rubric_points_json,
           accepted_alternates_json, explanation_text, updated_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        generateId('hwkey'),
        questionId,
        answerMode,
        JSON.stringify(incomingKey),
        rubricPoints ? JSON.stringify(rubricPoints) : null,
        acceptedAlternates ? JSON.stringify(acceptedAlternates) : null,
        explanationText,
        now
      )
    );

    snapshotQuestions.push({
      id: questionId,
      sortOrder,
      questionType: qType,
      promptText: q.promptText!.trim(),
      promptMediaUrl,
      hintText,
      points,
      isRequired: q.isRequired !== false,
      config: configObj,
      options: preparedOptions.map(o => ({
        id: o.id,
        optionKey: o.optionKey,
        optionText: o.optionText,
        rightId: o.rightId,
        rightText: o.rightText,
        sortOrder: o.sortOrder,
        mediaUrl: o.mediaUrl,
      })),
      answerKey: {
        answerMode,
        key: incomingKey,
        rubricPoints: rubricPoints ?? [],
        acceptedAlternates: acceptedAlternates ?? [],
        explanationText,
      },
    });
  }

  if (stmts.length > 0) {
    if (typeof db.batch === 'function') {
      await db.batch(stmts);
    } else {
      for (const s of stmts) await s.run();
    }
  }

  return {
    ok: true,
    totalPoints: Number(totalPoints.toFixed(2)),
    snapshotQuestions,
  };
}

async function loadVersionQuestionsForSnapshot(
  db: D1Database,
  homeworkId: string,
  versionId: string | null
): Promise<unknown[]> {
  const qRows = (await db.prepare(
    `SELECT * FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, versionId, versionId).all<any>()).results || [];

  const result = [];
  for (const q of qRows) {
    const opts = (await db.prepare(
      `SELECT * FROM homework_question_options WHERE question_id = ? ORDER BY sort_order ASC`
    ).bind(q.id).all<any>()).results || [];
    const keyRow = await db.prepare(
      `SELECT * FROM homework_question_keys WHERE question_id = ? LIMIT 1`
    ).bind(q.id).first<any>();

    result.push({
      id: q.id,
      sortOrder: Number(q.sort_order),
      questionType: q.question_type,
      promptText: q.prompt_text,
      promptMediaUrl: q.prompt_media_url ?? null,
      hintText: q.hint_text ?? null,
      points: Number(q.points),
      isRequired: q.is_required !== 0,
      config: parseJsonSafe<Record<string, unknown>>(q.config_json, {}),
      options: opts.map(o => ({
        id: o.id,
        optionKey: o.option_key,
        optionText: o.option_text,
        rightId: o.right_id ?? null,
        rightText: o.right_text ?? null,
        sortOrder: Number(o.sort_order),
        mediaUrl: o.media_url ?? null,
      })),
      answerKey: keyRow
        ? {
            answerMode: keyRow.answer_mode,
            key: parseJsonSafe<Record<string, unknown>>(keyRow.key_json, {}),
            rubricPoints: parseJsonSafe<unknown[]>(keyRow.rubric_points_json, []),
            acceptedAlternates: parseJsonSafe<string[]>(keyRow.accepted_alternates_json, []),
            explanationText: keyRow.explanation_text ?? null,
          }
        : null,
    });
  }
  return result;
}

function buildCompleteVersionSnapshotPayload(params: {
  title: string;
  details: string | null;
  kind: string;
  groupId: string;
  subjectId: string;
  dueDate: string;
  dueAt: number | null;
  availableFrom: number | null;
  durationMinutes: number | null;
  maxAttempts: number;
  allowRetry: boolean;
  allowLateSubmission: boolean;
  shuffleQuestions: boolean;
  shuffleOptions: boolean;
  resultVisibility: string;
  showCorrectAnswersAfterClose: boolean;
  allowResubmission: boolean;
  allowMultipleFiles: boolean;
  totalPoints: number;
  mediaUrls: string[];
  gradingPolicySnapshot: GradingThresholds;
  questions: unknown[];
  publishedAt: number | null;
  updatedAt: number;
}): string {
  return JSON.stringify({
    title: params.title,
    details: params.details,
    kind: params.kind,
    groupId: params.groupId,
    subjectId: params.subjectId,
    dueDate: params.dueDate,
    dueAt: params.dueAt,
    availableFrom: params.availableFrom,
    durationMinutes: params.durationMinutes,
    maxAttempts: params.maxAttempts,
    allowRetry: params.allowRetry,
    allowLateSubmission: params.allowLateSubmission,
    shuffleQuestions: params.shuffleQuestions,
    shuffleOptions: params.shuffleOptions,
    resultVisibility: params.resultVisibility,
    showCorrectAnswersAfterClose: params.showCorrectAnswersAfterClose,
    allowResubmission: params.allowResubmission,
    allowMultipleFiles: params.allowMultipleFiles,
    totalPoints: params.totalPoints,
    mediaUrls: params.mediaUrls,
    gradingPolicySnapshot: params.gradingPolicySnapshot,
    questions: params.questions,
    publishedAt: params.publishedAt,
    updatedAt: params.updatedAt,
  });
}

async function publishHomeworkInternal(
  dbOrEnv: D1Database | Env,
  data: {
    homeworkId: string;
    versionId: string;
    versionNumber: number;
    title: string;
    details: string | null;
    kind: string;
    dueDate: string;
    dueAt: number | null;
    availableFrom: number | null;
    durationMinutes: number | null;
    maxAttempts: number;
    allowRetry: number;
    allowLateSubmission: number;
    shuffleQuestions: number;
    shuffleOptions: number;
    resultVisibility: string;
    showCorrectAnswersAfterClose: number;
    allowResubmission: number;
    allowMultipleFiles: number;
    totalPoints: number;
    mediaUrls: string[];
    snapshotQuestions: unknown[];
    groupId: string;
    subjectId: string;
    actorId: string;
    now: number;
    publishReason?: string | null;
    notificationType?: 'HOMEWORK_PUBLISHED' | 'HOMEWORK_UPDATED';
    idempotencyKey?: string | null;
    isExistingDraftVersion?: boolean;
  }
): Promise<{ alreadyProcessed: boolean; cachedResponse?: Record<string, unknown> }> {
  const db: D1Database = 'DB' in dbOrEnv ? dbOrEnv.DB : dbOrEnv;
  const gradingPolicy = await loadGradingThresholds(db, data.groupId);
  const policySnapshotJson = JSON.stringify(gradingPolicy);
  const mediaUrlsJson = data.mediaUrls.length > 0 ? JSON.stringify(data.mediaUrls) : null;
  const snapshotJson = buildCompleteVersionSnapshotPayload({
    title: data.title,
    details: data.details,
    kind: data.kind,
    groupId: data.groupId,
    subjectId: data.subjectId,
    dueDate: data.dueDate,
    dueAt: data.dueAt,
    availableFrom: data.availableFrom,
    durationMinutes: data.durationMinutes,
    maxAttempts: data.maxAttempts,
    allowRetry: data.allowRetry === 1,
    allowLateSubmission: data.allowLateSubmission !== 0,
    shuffleQuestions: data.shuffleQuestions !== 0,
    shuffleOptions: data.shuffleOptions !== 0,
    resultVisibility: data.resultVisibility,
    showCorrectAnswersAfterClose: data.showCorrectAnswersAfterClose === 1,
    allowResubmission: data.allowResubmission !== 0,
    allowMultipleFiles: data.allowMultipleFiles !== 0,
    totalPoints: data.totalPoints,
    mediaUrls: data.mediaUrls,
    gradingPolicySnapshot: gradingPolicy,
    questions: data.snapshotQuestions,
    publishedAt: data.now,
    updatedAt: data.now,
  });

  if (data.idempotencyKey) {
    try {
      const cached = await db.prepare(
        `SELECT response_json FROM homework_publish_idempotency
         WHERE homework_id = ? AND idempotency_key = ? LIMIT 1`
      ).bind(data.homeworkId, data.idempotencyKey).first<{ response_json: string }>();
      if (cached?.response_json) {
        return {
          alreadyProcessed: true,
          cachedResponse: parseJsonSafe<Record<string, unknown>>(cached.response_json, {}),
        };
      }
    } catch {
      // Ignore if idempotency table absent in minimal unit test DBs
    }
  }

  const stmts: D1PreparedStatement[] = [];

  // Mark previously published versions as SUPERSEDED without ever mutating their snapshots
  stmts.push(
    db.prepare(
      `UPDATE homework_versions
       SET version_status = 'SUPERSEDED', updated_at = ?
       WHERE homework_id = ? AND id != ? AND version_status = 'PUBLISHED'`
    ).bind(data.now, data.homeworkId, data.versionId)
  );

  if (data.isExistingDraftVersion) {
    stmts.push(
      db.prepare(
        `UPDATE homework_versions
         SET title = ?, details = ?, kind = ?, due_date = ?, due_at = ?, available_from = ?,
             duration_minutes = ?, max_attempts = ?, allow_retry = ?, allow_late_submission = ?,
             shuffle_questions = ?, shuffle_options = ?, result_visibility = ?,
             show_correct_answers_after_close = ?, allow_resubmission = ?, allow_multiple_files = ?,
             total_points = ?, media_urls_json = ?, grading_policy_id = ?, grading_policy_snapshot_json = ?,
             version_status = 'PUBLISHED', publish_reason = ?, published_by = ?, published_at = ?,
             snapshot_json = ?, updated_at = ?
         WHERE id = ? AND homework_id = ?`
      ).bind(
        data.title,
        data.details,
        data.kind,
        data.dueDate,
        data.dueAt,
        data.availableFrom,
        data.durationMinutes,
        data.maxAttempts,
        data.allowRetry,
        data.allowLateSubmission,
        data.shuffleQuestions,
        data.shuffleOptions,
        data.resultVisibility,
        data.showCorrectAnswersAfterClose,
        data.allowResubmission,
        data.allowMultipleFiles,
        data.totalPoints,
        mediaUrlsJson,
        gradingPolicy.id,
        policySnapshotJson,
        data.publishReason ?? null,
        data.actorId,
        data.now,
        snapshotJson,
        data.now,
        data.versionId,
        data.homeworkId
      )
    );
  } else {
    stmts.push(
      db.prepare(
        `INSERT INTO homework_versions (
           id, homework_id, version_number, title, details, kind, due_date, due_at,
           duration_minutes, max_attempts, allow_retry, allow_late_submission,
           shuffle_questions, shuffle_options, result_visibility, show_correct_answers_after_close,
           allow_resubmission, allow_multiple_files, total_points, snapshot_json, created_by, created_at,
           group_id, subject_id, available_from, published_at, media_urls_json,
           grading_policy_id, grading_policy_snapshot_json, version_status, publish_reason, published_by, updated_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PUBLISHED', ?, ?, ?)`
      ).bind(
        data.versionId,
        data.homeworkId,
        data.versionNumber,
        data.title,
        data.details,
        data.kind,
        data.dueDate,
        data.dueAt,
        data.durationMinutes,
        data.maxAttempts,
        data.allowRetry,
        data.allowLateSubmission,
        data.shuffleQuestions,
        data.shuffleOptions,
        data.resultVisibility,
        data.showCorrectAnswersAfterClose,
        data.allowResubmission,
        data.allowMultipleFiles,
        data.totalPoints,
        snapshotJson,
        data.actorId,
        data.now,
        data.groupId,
        data.subjectId,
        data.availableFrom,
        data.now,
        mediaUrlsJson,
        gradingPolicy.id,
        policySnapshotJson,
        data.publishReason ?? null,
        data.actorId,
        data.now
      )
    );
  }

  stmts.push(
    db.prepare(
      `UPDATE homeworks
       SET title = ?,
           details = ?,
           kind = ?,
           due_date = ?,
           due_at = ?,
           available_from = ?,
           duration_minutes = ?,
           max_attempts = ?,
           allow_retry = ?,
           allow_late_submission = ?,
           shuffle_questions = ?,
           shuffle_options = ?,
           result_visibility = ?,
           show_correct_answers_after_close = ?,
           allow_resubmission = ?,
           allow_multiple_files = ?,
           media_urls = ?,
           grading_policy_id = ?,
           status = 'PUBLISHED',
           is_official = 1,
           total_points = ?,
           published_at = COALESCE(published_at, ?),
           published_version_id = ?,
           draft_version_id = NULL,
           updated_at = ?
       WHERE id = ?`
    ).bind(
      data.title,
      data.details,
      data.kind,
      data.dueDate,
      data.dueAt,
      data.availableFrom,
      data.durationMinutes,
      data.maxAttempts,
      data.allowRetry,
      data.allowLateSubmission,
      data.shuffleQuestions,
      data.shuffleOptions,
      data.resultVisibility,
      data.showCorrectAnswersAfterClose,
      data.allowResubmission,
      data.allowMultipleFiles,
      mediaUrlsJson,
      gradingPolicy.id,
      data.totalPoints,
      data.now,
      data.versionId,
      data.now,
      data.homeworkId
    )
  );

  if (typeof db.batch === 'function') {
    await db.batch(stmts);
  } else {
    for (const s of stmts) await s.run();
  }

  const notifType = data.notificationType ?? 'HOMEWORK_PUBLISHED';
  const studentRows = (await db.prepare(
    `SELECT gm.user_id
     FROM group_members gm
     JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
       AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
       AND UPPER(u.role) IN ('STUDENT', 'MEMBER')`
  ).bind(data.groupId).all<{ user_id: string }>()).results || [];

  await dispatchHomeworkNotifications(dbOrEnv, {
    userIds: studentRows.map(r => r.user_id),
    type: notifType,
    title: notifType === 'HOMEWORK_UPDATED' ? `إصدار محدث للواجب: ${data.title}` : `واجب جديد: ${data.title}`,
    body: notifType === 'HOMEWORK_UPDATED'
      ? `تم نشر الإصدار رقم ${data.versionNumber} من الواجب (موعد التسليم: ${data.dueDate}).`
      : `أصدر المعلم واجباً جديداً موعد تسليمه ${data.dueDate}.`,
    homeworkId: data.homeworkId,
    groupId: data.groupId,
    dedupeKey: `pub_${data.versionId}`,
    createdAt: data.now,
  });

  if (data.idempotencyKey) {
    try {
      const responsePayload = {
        success: true,
        homeworkId: data.homeworkId,
        status: 'PUBLISHED',
        publishedVersionId: data.versionId,
        versionNumber: data.versionNumber,
        gradingPolicySnapshot: gradingPolicy,
      };
      await db.prepare(
        `INSERT OR IGNORE INTO homework_publish_idempotency (
           homework_id, version_id, idempotency_key, response_json, created_at
         ) VALUES (?, ?, ?, ?, ?)`
      ).bind(data.homeworkId, data.versionId, data.idempotencyKey, JSON.stringify(responsePayload), data.now).run();
    } catch {
      // Ignore if idempotency table absent in unit test double
    }
  }

  return { alreadyProcessed: false };
}

export async function handleGetTeacherAssignments(user: UserContext, env: Env): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'هذه القائمة مخصصة للمعلمين المعيّنين فقط.', 403);
  }
  const assignments = await getTeacherAssignments(user, env.DB);
  return jsonResponse({ success: true, assignments });
}

export async function handleGetTeacherHomeworks(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'لوحة إدارة الواجبات مخصصة للمعلمين المعيّنين فقط.', 403);
  }

  const url = new URL(request.url);
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || '';
  const subjectIdFilter = url.searchParams.get('subjectId')?.trim() || '';
  const statusFilter = url.searchParams.get('status')?.trim().toUpperCase() || '';

  const assignments = await getTeacherAssignments(user, env.DB);
  const scopeSet = new Set(assignments.map(a => `${a.groupId}::${a.subjectId.toLowerCase()}`));

  let sql = `
    SELECT h.*,
           COALESCE(s.name_ar, h.subject_id) AS subject_name,
           COALESCE(s.icon, '📝') AS subject_icon,
           COALESCE(s.color_hex, '#00E5FF') AS color_hex,
           COALESCE(g.name, h.group_id) AS group_name,
           (SELECT COUNT(*) FROM homework_questions hq WHERE hq.homework_id = h.id AND (hq.version_id IS NULL OR hq.version_id = COALESCE(h.published_version_id, hq.version_id))) AS questions_count,
           (SELECT COUNT(*) FROM homework_student_progress hsp WHERE hsp.homework_id = h.id AND hsp.submitted_at IS NOT NULL) AS submitted_count,
           (SELECT COUNT(*) FROM homework_student_progress hsp WHERE hsp.homework_id = h.id AND hsp.status IN ('SUBMITTED', 'NEEDS_REVIEW')) AS pending_review_count,
           (SELECT COUNT(*) FROM homework_student_progress hsp WHERE hsp.homework_id = h.id AND hsp.status = 'GRADED') AS graded_count,
           (SELECT COUNT(*) FROM group_members gm JOIN users u ON u.id = gm.user_id WHERE gm.group_id = h.group_id AND gm.status = 'ACTIVE' AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE' AND UPPER(u.role) IN ('STUDENT', 'MEMBER')) AS target_students_count,
           (SELECT hv.version_number FROM homework_versions hv WHERE hv.id = h.published_version_id LIMIT 1) AS active_version_number,
           (SELECT hv2.version_number FROM homework_versions hv2 WHERE hv2.id = h.draft_version_id LIMIT 1) AS draft_version_number
    FROM homeworks h
    LEFT JOIN subjects s ON s.id = h.subject_id
    LEFT JOIN groups g ON g.id = h.group_id
    WHERE 1=1
  `;
  const binds: unknown[] = [];
  if (groupIdFilter) {
    sql += ` AND h.group_id = ?`;
    binds.push(groupIdFilter);
  }
  if (subjectIdFilter) {
    sql += ` AND LOWER(h.subject_id) = ?`;
    binds.push(subjectIdFilter.toLowerCase());
  }
  if (statusFilter && statusFilter !== 'ALL') {
    sql += ` AND COALESCE(h.status, 'PUBLISHED') = ?`;
    binds.push(statusFilter);
  }
  sql += ` ORDER BY CASE COALESCE(h.status, 'PUBLISHED') WHEN 'DRAFT' THEN 0 WHEN 'PUBLISHED' THEN 1 WHEN 'CLOSED' THEN 2 ELSE 3 END, h.created_at DESC`;

  const rawRows = (await env.DB.prepare(sql).bind(...binds).all<any>()).results || [];
  const filtered = liveUser.role === Role.TEACHER
    ? rawRows.filter(r => scopeSet.has(`${r.group_id}::${String(r.subject_id).toLowerCase()}`))
    : rawRows;

  const homeworks = filtered.map(r => {
    const mediaUrls = parseJsonSafe<string[]>(r.media_urls, []);
    const qCount = Number(r.questions_count ?? 0);
    const pendingRev = Number(r.pending_review_count ?? 0);
    const totalStuds = Number(r.target_students_count ?? 0);
    const gradedCnt = Number(r.graded_count ?? 0);
    return {
      id: r.id,
      groupId: r.group_id,
      groupName: r.group_name || r.group_id,
      subjectId: r.subject_id,
      subjectName: r.subject_name || r.subject_id,
      subjectIcon: r.subject_icon || '📝',
      colorHex: r.color_hex || '#00E5FF',
      title: r.title,
      details: r.details ?? null,
      studyDate: r.study_date,
      dueDate: r.due_date,
      dueAt: r.due_at ?? null,
      availableFrom: r.available_from ?? null,
      homeworkMode: r.homework_mode || 'LEGACY',
      kind: r.kind || 'NOTEBOOK',
      status: r.status || 'PUBLISHED',
      durationMinutes: r.duration_minutes ?? null,
      maxAttempts: Number(r.max_attempts ?? 1),
      allowRetry: r.allow_retry === 1,
      allowLateSubmission: r.allow_late_submission !== 0,
      shuffleQuestions: r.shuffle_questions !== 0,
      shuffleOptions: r.shuffle_options !== 0,
      resultVisibility: r.result_visibility || 'AFTER_REVIEW',
      showCorrectAnswersAfterClose: r.show_correct_answers_after_close === 1,
      allowResubmission: r.allow_resubmission !== 0,
      allowMultipleFiles: r.allow_multiple_files !== 0,
      totalPoints: Number(r.total_points ?? 0),
      questionsCount: qCount,
      questionCount: qCount,
      submittedCount: Number(r.submitted_count ?? 0),
      pendingReviewCount: pendingRev,
      needsReviewCount: pendingRev,
      gradedCount: gradedCnt,
      targetStudentsCount: totalStuds,
      totalStudents: totalStuds,
      mediaUrls,
      publishedVersionId: r.published_version_id ?? null,
      versionNumber: r.active_version_number != null ? Number(r.active_version_number) : null,
      draftVersionId: r.draft_version_id ?? null,
      draftVersionNumber: r.draft_version_number != null ? Number(r.draft_version_number) : null,
      publishedAt: r.published_at ?? null,
      createdAt: Number(r.created_at),
      updatedAt: Number(r.updated_at ?? r.created_at),
    };
  });

  return jsonResponse({ success: true, assignments, homeworks });
}

export async function handleCreateHomeworkV2(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  let body: {
    id?: string;
    groupId?: string;
    subjectId?: string;
    title?: string;
    details?: string | null;
    studyDate?: string;
    dueDate?: string;
    dueAt?: number | null;
    availableFrom?: number | null;
    kind?: string;
    status?: string;
    durationMinutes?: number | null;
    maxAttempts?: number;
    allowRetry?: boolean;
    allowLateSubmission?: boolean;
    shuffleQuestions?: boolean;
    shuffleOptions?: boolean;
    resultVisibility?: string;
    showCorrectAnswersAfterClose?: boolean;
    allowResubmission?: boolean;
    allowMultipleFiles?: boolean;
    mediaUrls?: string[];
    pageNumbers?: string | null;
    questionNumbers?: string | null;
    questions?: QuestionInput[];
    idempotencyKey?: string | null;
    publishReason?: string | null;
  };
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة البيانات المرسلة غير صالحة');
  }

  const groupId = body.groupId?.trim() || '';
  const subjectId = body.subjectId?.trim() || '';
  const title = body.title?.trim() || '';
  const dueDate = body.dueDate?.trim() || '';

  if (!groupId || !subjectId || !title || !dueDate) {
    return errorResponse('INVALID_INPUT', 'الشعبة والمادة والعنوان وتاريخ التسليم حقول إلزامية.');
  }
  if (!isValidIsoDate(dueDate)) {
    return errorResponse('INVALID_INPUT', 'صيغة تاريخ التسليم غير صحيحة (YYYY-MM-DD).');
  }

  const auth = await authorizeTeacherForSubject(user, groupId, subjectId, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_CREATE_HOMEWORK_V2',
  });
  if (!auth.authorized) return auth.response!;

  const kind = (body.kind || 'NOTEBOOK').trim().toUpperCase();
  if (!HOMEWORK_KINDS.has(kind)) {
    return errorResponse('INVALID_HOMEWORK_KIND', 'نوع الواجب غير مدعوم.');
  }

  const resultVisibility = (body.resultVisibility || 'AFTER_REVIEW').trim().toUpperCase();
  if (!RESULT_VISIBILITY_MODES.has(resultVisibility)) {
    return errorResponse('INVALID_RESULT_VISIBILITY', 'وضع إظهار الدرجة غير صالح.');
  }

  const mediaUrls = Array.isArray(body.mediaUrls) ? body.mediaUrls.map(u => String(u).trim()).filter(Boolean) : [];
  if (mediaUrls.length > 0) {
    const mediaCheck = await validateMediaAttachmentAccess(user, mediaUrls, env.DB);
    if (mediaCheck) return mediaCheck;
  }

  const requestedPublish = (body.status || 'DRAFT').trim().toUpperCase() === 'PUBLISHED';
  const questions = Array.isArray(body.questions) ? body.questions : [];
  if (requestedPublish) {
    if ((kind === 'INTERACTIVE' || kind === 'HYBRID') && questions.length === 0) {
      return errorResponse('EMPTY_QUESTIONS', 'لا يمكن نشر واجب تفاعلي أو هجين بدون أسئلة.', 422);
    }
    if (kind === 'IMAGE' && mediaUrls.length === 0) {
      return errorResponse('EMPTY_MEDIA', 'الواجب المعتمد على الصور يتطلب إرفاق صورة واحدة على الأقل قبل النشر.', 422);
    }
  }

  const idempotencyKey =
    request.headers.get('Idempotency-Key')?.trim() ||
    body.idempotencyKey?.trim() ||
    null;

  const hwId = body.id?.trim() || generateId('hw');
  const existing = await env.DB.prepare(`SELECT id, status, total_points, published_version_id FROM homeworks WHERE id = ? LIMIT 1`)
    .bind(hwId).first<any>();
  if (existing) {
    if (idempotencyKey && body.id?.trim()) {
      return jsonResponse({
        success: true,
        idempotentReplay: true,
        homeworkId: existing.id,
        status: existing.status,
        totalPoints: Number(existing.total_points || 0),
        publishedVersionId: existing.published_version_id ?? null,
        message: 'تم إنشاء هذا الواجب مسبقاً.',
      });
    }
    return errorResponse('HOMEWORK_EXISTS', 'يوجد واجب مسجل بهذا المعرّف بالفعل.', 409);
  }

  const now = Date.now();
  const studyDate = body.studyDate && isValidIsoDate(body.studyDate)
    ? body.studyDate
    : new Date().toISOString().slice(0, 10);
  const versionId = generateId('hwv');
  const mediaUrlsJson = mediaUrls.length > 0 ? JSON.stringify(mediaUrls) : null;

  await env.DB.prepare(
    `INSERT INTO homeworks (
       id, group_id, study_date, due_date, subject_id, title, details,
       page_numbers, question_numbers, task_type, media_urls, is_official, created_by, created_at,
       homework_mode, kind, status, available_from, due_at, duration_minutes, max_attempts,
       allow_retry, allow_late_submission, shuffle_questions, shuffle_options, result_visibility,
       show_correct_answers_after_close, allow_resubmission, allow_multiple_files,
       total_points, published_at, published_version_id, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'HOMEWORK', ?, 1, ?, ?, 'V2', ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, NULL, NULL, ?)`
  ).bind(
    hwId,
    groupId,
    studyDate,
    dueDate,
    subjectId,
    title,
    body.details?.trim() || null,
    body.pageNumbers?.trim() || null,
    body.questionNumbers?.trim() || null,
    mediaUrlsJson,
    user.userId,
    now,
    kind,
    body.availableFrom ?? null,
    body.dueAt ?? null,
    body.durationMinutes ?? null,
    Math.max(1, Number(body.maxAttempts ?? 1)),
    body.allowRetry ? 1 : 0,
    body.allowLateSubmission === false ? 0 : 1,
    body.shuffleQuestions === false ? 0 : 1,
    body.shuffleOptions === false ? 0 : 1,
    resultVisibility,
    body.showCorrectAnswersAfterClose ? 1 : 0,
    body.allowResubmission === false ? 0 : 1,
    body.allowMultipleFiles === false ? 0 : 1,
    now
  ).run();

  for (let i = 0; i < mediaUrls.length; i++) {
    const internalMediaId = mediaUrls[i].match(/\/api\/v1\/media\/([A-Za-z0-9_-]+)/)?.[1] || `ext_${i + 1}`;
    await env.DB.prepare(
      `INSERT OR IGNORE INTO homework_media (id, homework_id, media_id, url, page_order, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`
    ).bind(generateId('hwm'), hwId, internalMediaId, mediaUrls[i], i + 1, now).run();
  }

  let totalPoints = 0;
  let snapshotQuestions: unknown[] = [];
  if (questions.length > 0) {
    const persisted = await validateAndPersistQuestions({
      db: env.DB,
      user,
      homeworkId: hwId,
      versionId,
      subjectId,
      questions,
      replaceExistingInDraft: true,
    });
    if (!persisted.ok) {
      await env.DB.prepare(`DELETE FROM homeworks WHERE id = ?`).bind(hwId).run();
      return persisted.response;
    }
    totalPoints = persisted.totalPoints;
    snapshotQuestions = persisted.snapshotQuestions;
  }

  if (requestedPublish) {
    await publishHomeworkInternal(env, {
      homeworkId: hwId,
      versionId,
      versionNumber: 1,
      title,
      details: body.details?.trim() || null,
      kind,
      dueDate,
      dueAt: body.dueAt ?? null,
      availableFrom: body.availableFrom ?? null,
      durationMinutes: body.durationMinutes ?? null,
      maxAttempts: Math.max(1, Number(body.maxAttempts ?? 1)),
      allowRetry: body.allowRetry ? 1 : 0,
      allowLateSubmission: body.allowLateSubmission === false ? 0 : 1,
      shuffleQuestions: body.shuffleQuestions === false ? 0 : 1,
      shuffleOptions: body.shuffleOptions === false ? 0 : 1,
      resultVisibility,
      showCorrectAnswersAfterClose: body.showCorrectAnswersAfterClose ? 1 : 0,
      allowResubmission: body.allowResubmission === false ? 0 : 1,
      allowMultipleFiles: body.allowMultipleFiles === false ? 0 : 1,
      totalPoints,
      mediaUrls,
      snapshotQuestions,
      groupId,
      subjectId,
      actorId: user.userId,
      now,
      publishReason: body.publishReason?.trim() || 'النشر الأول للواجب',
      notificationType: 'HOMEWORK_PUBLISHED',
      idempotencyKey,
    });
  } else {
    await env.DB.prepare(`UPDATE homeworks SET total_points = ?, updated_at = ? WHERE id = ?`)
      .bind(totalPoints, now, hwId).run();
  }

  return jsonResponse({
    success: true,
    homeworkId: hwId,
    status: requestedPublish ? 'PUBLISHED' : 'DRAFT',
    totalPoints,
    publishedVersionId: requestedPublish ? versionId : null,
    versionNumber: requestedPublish ? 1 : null,
    message: requestedPublish ? 'تم نشر الواجب للشعبة بنجاح' : 'تم حفظ مسودة الواجب بنجاح',
  }, 201);
}

export async function handleGetTeacherHomeworkDetail(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT h.*, COALESCE(s.name_ar, h.subject_id) AS subject_name, COALESCE(g.name, h.group_id) AS group_name
     FROM homeworks h
     LEFT JOIN subjects s ON s.id = h.subject_id
     LEFT JOIN groups g ON g.id = h.group_id
     WHERE h.id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();

  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_VIEW_HOMEWORK_KEYS',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const activeVersionId = hw.published_version_id ?? null;
  const questions = await loadVersionQuestionsForSnapshot(env.DB, homeworkId, activeVersionId);
  const mediaUrls = parseJsonSafe<string[]>(hw.media_urls, []);

  const attemptsCountRow = await env.DB.prepare(
    `SELECT COUNT(*) AS cnt FROM homework_attempts WHERE homework_id = ?`
  ).bind(homeworkId).first<{ cnt: number }>();

  const versionsRows = (await env.DB.prepare(
    `SELECT hv.id, hv.version_number, hv.title, hv.total_points, hv.version_status,
            hv.publish_reason, hv.published_by, hv.published_at, hv.created_by, hv.created_at, hv.updated_at,
            COALESCE(u.full_name, hv.published_by, hv.created_by) AS actor_name
     FROM homework_versions hv
     LEFT JOIN users u ON u.id = COALESCE(hv.published_by, hv.created_by)
     WHERE hv.homework_id = ?
     ORDER BY hv.version_number DESC`
  ).bind(homeworkId).all<any>().catch(() => ({ results: [] }))).results || [];

  let draftVersionPayload: unknown = null;
  if (hw.draft_version_id) {
    const dv = await env.DB.prepare(`SELECT * FROM homework_versions WHERE id = ? LIMIT 1`)
      .bind(hw.draft_version_id).first<any>().catch(() => null);
    if (dv) {
      const dvSnap = parseJsonSafe<Record<string, unknown>>(dv.snapshot_json, {});
      draftVersionPayload = {
        id: dv.id,
        versionNumber: Number(dv.version_number),
        versionStatus: dv.version_status || 'DRAFT',
        title: dv.title,
        details: dv.details ?? null,
        kind: dv.kind,
        dueDate: dv.due_date,
        dueAt: dv.due_at ?? null,
        availableFrom: dv.available_from ?? null,
        durationMinutes: dv.duration_minutes ?? null,
        maxAttempts: Number(dv.max_attempts ?? 1),
        allowRetry: dv.allow_retry === 1,
        allowLateSubmission: dv.allow_late_submission !== 0,
        shuffleQuestions: dv.shuffle_questions !== 0,
        shuffleOptions: dv.shuffle_options !== 0,
        resultVisibility: dv.result_visibility || 'AFTER_REVIEW',
        showCorrectAnswersAfterClose: dv.show_correct_answers_after_close === 1,
        allowResubmission: dv.allow_resubmission !== 0,
        allowMultipleFiles: dv.allow_multiple_files !== 0,
        totalPoints: Number(dv.total_points ?? 0),
        mediaUrls: parseJsonSafe<string[]>(dv.media_urls_json, []),
        publishReason: dv.publish_reason ?? null,
        updatedAt: Number(dv.updated_at ?? dv.created_at),
        questions: Array.isArray(dvSnap.questions) ? dvSnap.questions : [],
      };
    }
  }

  const activeVerRow = versionsRows.find(v => v.id === activeVersionId);

  return jsonResponse({
    success: true,
    homework: {
      id: hw.id,
      groupId: hw.group_id,
      groupName: hw.group_name,
      subjectId: hw.subject_id,
      subjectName: hw.subject_name,
      title: hw.title,
      details: hw.details ?? null,
      studyDate: hw.study_date,
      dueDate: hw.due_date,
      dueAt: hw.due_at ?? null,
      availableFrom: hw.available_from ?? null,
      homeworkMode: hw.homework_mode || 'LEGACY',
      kind: hw.kind || 'NOTEBOOK',
      status: hw.status || 'PUBLISHED',
      durationMinutes: hw.duration_minutes ?? null,
      maxAttempts: Number(hw.max_attempts ?? 1),
      allowRetry: hw.allow_retry === 1,
      allowLateSubmission: hw.allow_late_submission !== 0,
      shuffleQuestions: hw.shuffle_questions !== 0,
      shuffleOptions: hw.shuffle_options !== 0,
      resultVisibility: hw.result_visibility || 'AFTER_REVIEW',
      showCorrectAnswersAfterClose: hw.show_correct_answers_after_close === 1,
      allowResubmission: hw.allow_resubmission !== 0,
      allowMultipleFiles: hw.allow_multiple_files !== 0,
      totalPoints: Number(hw.total_points ?? 0),
      mediaUrls,
      publishedVersionId: activeVersionId,
      versionNumber: activeVerRow ? Number(activeVerRow.version_number) : null,
      draftVersionId: hw.draft_version_id ?? null,
      attemptsCount: Number(attemptsCountRow?.cnt || 0),
      allowedQuestionTypes: getAllowedQuestionTypesForSubject(hw.subject_id),
    },
    questions,
    draftVersion: draftVersionPayload,
    versions: versionsRows.map(v => ({
      id: v.id,
      versionNumber: Number(v.version_number),
      versionStatus: v.version_status || 'PUBLISHED',
      title: v.title,
      totalPoints: Number(v.total_points ?? 0),
      publishedBy: v.published_by ?? v.created_by,
      publishedByName: v.actor_name ?? null,
      publishedAt: v.published_at ?? null,
      publishReason: v.publish_reason ?? null,
      createdAt: Number(v.created_at),
      updatedAt: Number(v.updated_at ?? v.created_at),
    })),
  });
}

async function saveStagedDraftVersionInternal(params: {
  hw: any;
  user: UserContext;
  body: any;
  env: Env;
}): Promise<Response> {
  const { hw, user, body, env } = params;
  const homeworkId = hw.id;
  const now = Date.now();

  if (body.dueDate !== undefined && !isValidIsoDate(String(body.dueDate))) {
    return errorResponse('INVALID_INPUT', 'تاريخ التسليم غير صالح.');
  }

  const title = typeof body.title === 'string' && body.title.trim() ? body.title.trim() : hw.title;
  const dueDate = typeof body.dueDate === 'string' ? body.dueDate.trim() : hw.due_date;
  const dueAt = body.dueAt !== undefined ? body.dueAt : hw.due_at ?? null;
  const availableFrom = body.availableFrom !== undefined ? body.availableFrom : hw.available_from ?? null;
  const details = body.details !== undefined ? (body.details?.trim() || null) : hw.details;
  const kind = body.kind ? String(body.kind).trim().toUpperCase() : hw.kind;
  const durationMinutes = body.durationMinutes !== undefined ? body.durationMinutes : hw.duration_minutes ?? null;
  const maxAttempts = Math.max(1, Number(body.maxAttempts ?? hw.max_attempts ?? 1));
  const allowRetry = body.allowRetry !== undefined ? (body.allowRetry ? 1 : 0) : hw.allow_retry;
  const allowLateSubmission = body.allowLateSubmission !== undefined
    ? (body.allowLateSubmission ? 1 : 0)
    : hw.allow_late_submission;
  const shuffleQuestions = body.shuffleQuestions !== undefined
    ? (body.shuffleQuestions ? 1 : 0)
    : hw.shuffle_questions;
  const shuffleOptions = body.shuffleOptions !== undefined
    ? (body.shuffleOptions ? 1 : 0)
    : hw.shuffle_options;
  const resultVisibility = body.resultVisibility
    ? String(body.resultVisibility).trim().toUpperCase()
    : hw.result_visibility;
  const showCorrectAnswersAfterClose = body.showCorrectAnswersAfterClose !== undefined
    ? (body.showCorrectAnswersAfterClose ? 1 : 0)
    : hw.show_correct_answers_after_close;
  const allowResubmission = body.allowResubmission !== undefined
    ? (body.allowResubmission ? 1 : 0)
    : hw.allow_resubmission;
  const allowMultipleFiles = body.allowMultipleFiles !== undefined
    ? (body.allowMultipleFiles ? 1 : 0)
    : hw.allow_multiple_files;

  let mediaUrls = parseJsonSafe<string[]>(hw.media_urls, []);
  if (Array.isArray(body.mediaUrls)) {
    mediaUrls = body.mediaUrls.map((u: unknown) => String(u).trim()).filter(Boolean);
    const check = await validateMediaAttachmentAccess(user, mediaUrls, env.DB);
    if (check) return check;
  }

  let draftVersionId: string = hw.draft_version_id || '';
  let draftVersionNumber = 1;
  let existingDraftRow: any = null;
  if (draftVersionId) {
    existingDraftRow = await env.DB.prepare(
      `SELECT * FROM homework_versions WHERE id = ? AND homework_id = ? AND version_status = 'DRAFT' LIMIT 1`
    ).bind(draftVersionId, homeworkId).first<any>();
  }

  if (existingDraftRow) {
    draftVersionNumber = Number(existingDraftRow.version_number);
  } else {
    draftVersionId = generateId('hwv');
    const verRow = await env.DB.prepare(
      `SELECT COALESCE(MAX(version_number), 0) AS max_ver FROM homework_versions WHERE homework_id = ?`
    ).bind(homeworkId).first<{ max_ver: number }>();
    draftVersionNumber = Number(verRow?.max_ver || 0) + 1;
  }

  let totalPoints = Number(existingDraftRow?.total_points ?? hw.total_points ?? 0);
  let snapshotQuestions: unknown[] = [];

  if (Array.isArray(body.questions)) {
    const persisted = await validateAndPersistQuestions({
      db: env.DB,
      user,
      homeworkId,
      versionId: draftVersionId,
      subjectId: hw.subject_id,
      questions: body.questions,
      replaceExistingInDraft: true,
      deleteScopeVersionId: draftVersionId,
    });
    if (!persisted.ok) return persisted.response;
    totalPoints = persisted.totalPoints;
    snapshotQuestions = persisted.snapshotQuestions;
  } else if (existingDraftRow) {
    snapshotQuestions = parseJsonSafe<{ questions?: unknown[] }>(existingDraftRow.snapshot_json, {}).questions || [];
  } else {
    // Copy currently published questions into this staged draft version so draft is self-contained
    const currentQuestions = await loadVersionQuestionsForSnapshot(env.DB, homeworkId, hw.published_version_id ?? null);
    const copiedInputs: QuestionInput[] = (currentQuestions as any[]).map(q => ({
      questionType: q.questionType,
      promptText: q.promptText,
      promptMediaUrl: q.promptMediaUrl,
      hintText: q.hintText,
      points: q.points,
      isRequired: q.isRequired,
      config: q.config,
      options: (q.options || []).map((o: any) => ({
        optionKey: o.optionKey,
        optionText: o.optionText,
        rightText: o.rightText,
        sortOrder: o.sortOrder,
        mediaUrl: o.mediaUrl,
        isCorrect: Array.isArray(q.answerKey?.key?.correctOptionIds)
          ? q.answerKey.key.correctOptionIds.includes(o.id)
          : undefined,
      })),
      answerKey: q.answerKey || undefined,
    }));
    if (copiedInputs.length > 0) {
      const persisted = await validateAndPersistQuestions({
        db: env.DB,
        user,
        homeworkId,
        versionId: draftVersionId,
        subjectId: hw.subject_id,
        questions: copiedInputs,
        replaceExistingInDraft: false,
      });
      if (!persisted.ok) return persisted.response;
      totalPoints = persisted.totalPoints;
      snapshotQuestions = persisted.snapshotQuestions;
    }
  }

  const gradingPolicy = await loadGradingThresholds(env.DB, hw.group_id);
  const snapshotJson = buildCompleteVersionSnapshotPayload({
    title,
    details,
    kind,
    groupId: hw.group_id,
    subjectId: hw.subject_id,
    dueDate,
    dueAt,
    availableFrom,
    durationMinutes,
    maxAttempts,
    allowRetry: allowRetry === 1,
    allowLateSubmission: allowLateSubmission !== 0,
    shuffleQuestions: shuffleQuestions !== 0,
    shuffleOptions: shuffleOptions !== 0,
    resultVisibility,
    showCorrectAnswersAfterClose: showCorrectAnswersAfterClose === 1,
    allowResubmission: allowResubmission !== 0,
    allowMultipleFiles: allowMultipleFiles !== 0,
    totalPoints,
    mediaUrls,
    gradingPolicySnapshot: gradingPolicy,
    questions: snapshotQuestions,
    publishedAt: null,
    updatedAt: now,
  });

  const mediaUrlsJson = mediaUrls.length > 0 ? JSON.stringify(mediaUrls) : null;
  const publishReason = body.publishReason?.trim() || null;

  if (existingDraftRow) {
    await env.DB.prepare(
      `UPDATE homework_versions
       SET title = ?, details = ?, kind = ?, due_date = ?, due_at = ?, available_from = ?,
           duration_minutes = ?, max_attempts = ?, allow_retry = ?, allow_late_submission = ?,
           shuffle_questions = ?, shuffle_options = ?, result_visibility = ?,
           show_correct_answers_after_close = ?, allow_resubmission = ?, allow_multiple_files = ?,
           total_points = ?, media_urls_json = ?, grading_policy_id = ?, grading_policy_snapshot_json = ?,
           publish_reason = COALESCE(?, publish_reason), snapshot_json = ?, updated_at = ?
       WHERE id = ?`
    ).bind(
      title,
      details,
      kind,
      dueDate,
      dueAt,
      availableFrom,
      durationMinutes,
      maxAttempts,
      allowRetry,
      allowLateSubmission,
      shuffleQuestions,
      shuffleOptions,
      resultVisibility,
      showCorrectAnswersAfterClose,
      allowResubmission,
      allowMultipleFiles,
      totalPoints,
      mediaUrlsJson,
      gradingPolicy.id,
      JSON.stringify(gradingPolicy),
      publishReason,
      snapshotJson,
      now,
      draftVersionId
    ).run();
  } else {
    await env.DB.prepare(
      `INSERT INTO homework_versions (
         id, homework_id, version_number, title, details, kind, due_date, due_at,
         duration_minutes, max_attempts, allow_retry, allow_late_submission,
         shuffle_questions, shuffle_options, result_visibility, show_correct_answers_after_close,
         allow_resubmission, allow_multiple_files, total_points, snapshot_json, created_by, created_at,
         group_id, subject_id, available_from, published_at, media_urls_json,
         grading_policy_id, grading_policy_snapshot_json, version_status, publish_reason, published_by, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, 'DRAFT', ?, NULL, ?)`
    ).bind(
      draftVersionId,
      homeworkId,
      draftVersionNumber,
      title,
      details,
      kind,
      dueDate,
      dueAt,
      durationMinutes,
      maxAttempts,
      allowRetry,
      allowLateSubmission,
      shuffleQuestions,
      shuffleOptions,
      resultVisibility,
      showCorrectAnswersAfterClose,
      allowResubmission,
      allowMultipleFiles,
      totalPoints,
      snapshotJson,
      user.userId,
      now,
      hw.group_id,
      hw.subject_id,
      availableFrom,
      mediaUrlsJson,
      gradingPolicy.id,
      JSON.stringify(gradingPolicy),
      publishReason,
      now
    ).run();
  }

  // Only update pointer draft_version_id on homeworks; LIVE active fields & published_version_id remain unchanged!
  await env.DB.prepare(`UPDATE homeworks SET draft_version_id = ?, updated_at = ? WHERE id = ?`)
    .bind(draftVersionId, now, homeworkId).run();

  return jsonResponse({
    success: true,
    homeworkId,
    stagedDraft: true,
    versioned: false,
    draftVersionId,
    draftVersionNumber,
    publishedVersionId: hw.published_version_id ?? null,
    totalPoints,
    message: 'تم حفظ التعديلات في مسودة إصدار جديد دون المساس بالنسخة المنشورة حالياً. يمكنك معاينتها ثم تأكيد النشر.',
  });
}

export async function handleCreateOrUpdateDraftVersionV2(
  homeworkId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_STAGE_HOMEWORK_DRAFT_VERSION',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  if (hw.status === 'ARCHIVED') {
    return errorResponse('HOMEWORK_ARCHIVED', 'لا يمكن إنشاء مسودة تعديل لواجب مؤرشف.', 409);
  }

  let body: any = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة البيانات غير صالحة');
  }

  return saveStagedDraftVersionInternal({ hw, user, body, env });
}

export async function handlePreviewDraftVersionV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_PREVIEW_HOMEWORK_DRAFT_VERSION',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const draftId = hw.draft_version_id;
  if (!draftId) {
    return errorResponse('DRAFT_VERSION_NOT_FOUND', 'لا توجد مسودة إصدار جديدة قيد الإعداد لهذا الواجب.', 404);
  }

  const draftRow = await env.DB.prepare(
    `SELECT * FROM homework_versions WHERE id = ? AND homework_id = ? LIMIT 1`
  ).bind(draftId, homeworkId).first<any>();
  if (!draftRow) {
    return errorResponse('DRAFT_VERSION_NOT_FOUND', 'تعذر العثور على مسودة الإصدار الجديد.', 404);
  }

  const activeRow = hw.published_version_id
    ? await env.DB.prepare(`SELECT * FROM homework_versions WHERE id = ? LIMIT 1`).bind(hw.published_version_id).first<any>()
    : null;

  const draftSnap = parseJsonSafe<Record<string, any>>(draftRow.snapshot_json, {});
  const draftQuestions = Array.isArray(draftSnap.questions)
    ? draftSnap.questions
    : await loadVersionQuestionsForSnapshot(env.DB, homeworkId, draftRow.id);

  // Strip answer keys in studentPreviewQuestions so teacher previews exactly what students will see
  const studentPreviewQuestions = (draftQuestions as any[]).map((q, idx) => ({
    id: q.id,
    displayOrder: idx + 1,
    questionType: q.questionType,
    promptText: q.promptText,
    promptMediaUrl: q.promptMediaUrl ?? null,
    hintText: q.hintText ?? null,
    points: Number(q.points || 0),
    options: (q.options || []).map((o: any) => ({
      id: o.id,
      optionKey: o.optionKey,
      optionText: o.optionText,
      rightId: o.rightId ?? null,
      rightText: o.rightText ?? null,
    })),
  }));

  const changedFields: string[] = [];
  if (draftRow.title !== hw.title) changedFields.push('title');
  if ((draftRow.details ?? null) !== (hw.details ?? null)) changedFields.push('details');
  if (draftRow.due_date !== hw.due_date) changedFields.push('dueDate');
  if (Number(draftRow.total_points ?? 0) !== Number(hw.total_points ?? 0)) changedFields.push('totalPoints');
  if (draftRow.kind !== hw.kind) changedFields.push('kind');

  return jsonResponse({
    success: true,
    homeworkId,
    activeVersion: activeRow
      ? {
          id: activeRow.id,
          versionNumber: Number(activeRow.version_number),
          title: activeRow.title,
          dueDate: activeRow.due_date,
          totalPoints: Number(activeRow.total_points ?? 0),
        }
      : {
          id: hw.published_version_id ?? null,
          versionNumber: 1,
          title: hw.title,
          dueDate: hw.due_date,
          totalPoints: Number(hw.total_points ?? 0),
        },
    draftVersion: {
      id: draftRow.id,
      versionNumber: Number(draftRow.version_number),
      versionStatus: draftRow.version_status || 'DRAFT',
      title: draftRow.title,
      details: draftRow.details ?? null,
      kind: draftRow.kind,
      dueDate: draftRow.due_date,
      dueAt: draftRow.due_at ?? null,
      durationMinutes: draftRow.duration_minutes ?? null,
      maxAttempts: Number(draftRow.max_attempts ?? 1),
      totalPoints: Number(draftRow.total_points ?? 0),
      questionsCount: draftQuestions.length,
      mediaUrls: parseJsonSafe<string[]>(draftRow.media_urls_json, []),
      publishReason: draftRow.publish_reason ?? null,
      updatedAt: Number(draftRow.updated_at ?? draftRow.created_at),
    },
    changedFields,
    studentPreviewQuestions,
  });
}

export async function handlePublishDraftVersionV2(
  homeworkId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_PUBLISH_DRAFT_VERSION_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  let body: { idempotencyKey?: string; publishReason?: string } = {};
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
    try {
      const cached = await env.DB.prepare(
        `SELECT response_json FROM homework_publish_idempotency
         WHERE homework_id = ? AND idempotency_key = ? LIMIT 1`
      ).bind(homeworkId, idempotencyKey).first<{ response_json: string }>();
      if (cached?.response_json) {
        return jsonResponse({
          ...parseJsonSafe<Record<string, unknown>>(cached.response_json, {}),
          idempotentReplay: true,
          message: 'تم اعتماد ونشر هذه النسخة مسبقاً.',
        });
      }
    } catch {}
  }

  if (!hw.draft_version_id) {
    return errorResponse('DRAFT_VERSION_NOT_FOUND', 'لا توجد مسودة إصدار جديدة جاهزة للنشر.', 404);
  }

  const draftRow = await env.DB.prepare(
    `SELECT * FROM homework_versions WHERE id = ? AND homework_id = ? AND version_status = 'DRAFT' LIMIT 1`
  ).bind(hw.draft_version_id, homeworkId).first<any>();
  if (!draftRow) {
    return errorResponse('DRAFT_VERSION_NOT_FOUND', 'مسودة الإصدار المطلوبة غير موجودة أو تم نشرها بالفعل.', 409);
  }

  const draftSnap = parseJsonSafe<Record<string, any>>(draftRow.snapshot_json, {});
  const draftQuestions = Array.isArray(draftSnap.questions)
    ? draftSnap.questions
    : await loadVersionQuestionsForSnapshot(env.DB, homeworkId, draftRow.id);
  const mediaUrls = parseJsonSafe<string[]>(draftRow.media_urls_json, []);
  const kind = String(draftRow.kind || hw.kind || 'NOTEBOOK').toUpperCase();

  if ((kind === 'INTERACTIVE' || kind === 'HYBRID') && draftQuestions.length === 0) {
    return errorResponse('EMPTY_QUESTIONS', 'لا يمكن نشر واجب تفاعلي أو هجين بدون أسئلة.', 422);
  }
  if (kind === 'IMAGE' && mediaUrls.length === 0) {
    return errorResponse('EMPTY_MEDIA', 'الواجب المعتمد على الصور يتطلب صورة مرفقة واحدة على الأقل.', 422);
  }

  const now = Date.now();
  const result = await publishHomeworkInternal(env, {
    homeworkId,
    versionId: draftRow.id,
    versionNumber: Number(draftRow.version_number),
    title: draftRow.title,
    details: draftRow.details ?? null,
    kind,
    dueDate: draftRow.due_date,
    dueAt: draftRow.due_at ?? null,
    availableFrom: draftRow.available_from ?? null,
    durationMinutes: draftRow.duration_minutes ?? null,
    maxAttempts: Number(draftRow.max_attempts ?? 1),
    allowRetry: draftRow.allow_retry === 1 ? 1 : 0,
    allowLateSubmission: draftRow.allow_late_submission !== 0 ? 1 : 0,
    shuffleQuestions: draftRow.shuffle_questions !== 0 ? 1 : 0,
    shuffleOptions: draftRow.shuffle_options !== 0 ? 1 : 0,
    resultVisibility: draftRow.result_visibility || 'AFTER_REVIEW',
    showCorrectAnswersAfterClose: draftRow.show_correct_answers_after_close === 1 ? 1 : 0,
    allowResubmission: draftRow.allow_resubmission !== 0 ? 1 : 0,
    allowMultipleFiles: draftRow.allow_multiple_files !== 0 ? 1 : 0,
    totalPoints: Number(draftRow.total_points ?? 0),
    mediaUrls,
    snapshotQuestions: draftQuestions,
    groupId: hw.group_id,
    subjectId: hw.subject_id,
    actorId: user.userId,
    now,
    publishReason: body.publishReason?.trim() || draftRow.publish_reason || 'نشر نسخة محدثة من الواجب',
    notificationType: 'HOMEWORK_UPDATED',
    idempotencyKey,
    isExistingDraftVersion: true,
  });

  if (result.alreadyProcessed && result.cachedResponse) {
    return jsonResponse({ ...result.cachedResponse, idempotentReplay: true });
  }

  return jsonResponse({
    success: true,
    homeworkId,
    status: 'PUBLISHED',
    publishedVersionId: draftRow.id,
    versionNumber: Number(draftRow.version_number),
    message: `تم اعتماد ونشر الإصدار رقم ${draftRow.version_number} للطلبة مع حفظ المحاولات السابقة على إصداراتها الأصلية.`,
  });
}

export async function handleGetHomeworkVersionsV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT id, group_id, subject_id, published_version_id, draft_version_id FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_VIEW_HOMEWORK_VERSIONS',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const rows = (await env.DB.prepare(
    `SELECT hv.*, COALESCE(u.full_name, hv.published_by, hv.created_by) AS actor_name,
            (SELECT COUNT(*) FROM homework_attempts ha WHERE ha.version_id = hv.id) AS attempts_on_version
     FROM homework_versions hv
     LEFT JOIN users u ON u.id = COALESCE(hv.published_by, hv.created_by)
     WHERE hv.homework_id = ?
     ORDER BY hv.version_number DESC`
  ).bind(homeworkId).all<any>()).results || [];

  return jsonResponse({
    success: true,
    homeworkId,
    publishedVersionId: hw.published_version_id ?? null,
    draftVersionId: hw.draft_version_id ?? null,
    versions: rows.map(v => {
      const snap = parseJsonSafe<Record<string, any>>(v.snapshot_json, {});
      return {
        id: v.id,
        versionNumber: Number(v.version_number),
        versionStatus: v.version_status || (v.id === hw.published_version_id ? 'PUBLISHED' : 'SUPERSEDED'),
        title: v.title,
        dueDate: v.due_date,
        kind: v.kind,
        totalPoints: Number(v.total_points ?? 0),
        questionsCount: Array.isArray(snap.questions) ? snap.questions.length : 0,
        publishedBy: v.published_by ?? v.created_by,
        publishedByName: v.actor_name ?? null,
        publishedAt: v.published_at ?? null,
        publishReason: v.publish_reason ?? null,
        attemptsCount: Number(v.attempts_on_version ?? 0),
        gradingPolicySnapshot: parseJsonSafe(v.grading_policy_snapshot_json, null),
        createdAt: Number(v.created_at),
        updatedAt: Number(v.updated_at ?? v.created_at),
      };
    }),
  });
}

export async function handleUpdateHomeworkV2(
  homeworkId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_UPDATE_HOMEWORK_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  let body: any = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة البيانات غير صالحة');
  }

  // On any PUBLISHED homework, editing MUST go through Draft New Version unless explicitly confirmed
  if (hw.status === 'PUBLISHED') {
    if (body.confirmPublishNewVersion === true) {
      const stagedRes = await saveStagedDraftVersionInternal({ hw, user, body, env });
      if (!stagedRes.ok) return stagedRes;
      const stagedJson = (await stagedRes.json()) as { draftVersionId: string; draftVersionNumber: number };
      const refreshedHw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
      if (!refreshedHw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);
      const idempotencyKey = request.headers.get('Idempotency-Key')?.trim() || body.idempotencyKey?.trim() || null;
      return handlePublishDraftVersionV2(
        homeworkId,
        user,
        new Request('https://tanweer.invalid/publish-draft', {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}),
          },
          body: JSON.stringify({ publishReason: body.publishReason || 'تحديث ونشر إصدار جديد' }),
        }),
        env
      );
    }
    return saveStagedDraftVersionInternal({ hw, user, body, env });
  }

  // DRAFT homework can be edited directly before initial publication
  if (body.dueDate !== undefined && !isValidIsoDate(String(body.dueDate))) {
    return errorResponse('INVALID_INPUT', 'تاريخ التسليم غير صالح.');
  }

  const now = Date.now();
  const title = typeof body.title === 'string' && body.title.trim() ? body.title.trim() : hw.title;
  const dueDate = typeof body.dueDate === 'string' ? body.dueDate : hw.due_date;
  const details = body.details !== undefined ? (body.details?.trim() || null) : hw.details;
  const kind = body.kind ? String(body.kind).trim().toUpperCase() : hw.kind;
  const resultVisibility = body.resultVisibility
    ? String(body.resultVisibility).trim().toUpperCase()
    : hw.result_visibility;

  let nextTotalPoints = Number(hw.total_points || 0);
  if (Array.isArray(body.questions)) {
    const versionTarget = generateId('hwv');
    const persisted = await validateAndPersistQuestions({
      db: env.DB,
      user,
      homeworkId,
      versionId: versionTarget,
      subjectId: hw.subject_id,
      questions: body.questions,
      replaceExistingInDraft: true,
    });
    if (!persisted.ok) return persisted.response;
    nextTotalPoints = persisted.totalPoints;
  }

  let mediaUrlsJson = hw.media_urls;
  if (Array.isArray(body.mediaUrls)) {
    const clean = body.mediaUrls.map((u: unknown) => String(u).trim()).filter(Boolean);
    const check = await validateMediaAttachmentAccess(user, clean, env.DB);
    if (check) return check;
    mediaUrlsJson = clean.length > 0 ? JSON.stringify(clean) : null;
  }

  await env.DB.prepare(
    `UPDATE homeworks
     SET title = ?, details = ?, due_date = ?, due_at = ?, available_from = ?, kind = ?,
         duration_minutes = ?, max_attempts = ?, allow_retry = ?,
         allow_late_submission = ?, shuffle_questions = ?, shuffle_options = ?,
         result_visibility = ?, show_correct_answers_after_close = ?,
         allow_resubmission = ?, allow_multiple_files = ?,
         media_urls = ?, total_points = ?, updated_at = ?
     WHERE id = ?`
  ).bind(
    title,
    details,
    dueDate,
    body.dueAt !== undefined ? body.dueAt : hw.due_at,
    body.availableFrom !== undefined ? body.availableFrom : hw.available_from,
    kind,
    body.durationMinutes !== undefined ? body.durationMinutes : hw.duration_minutes,
    Math.max(1, Number(body.maxAttempts ?? hw.max_attempts ?? 1)),
    body.allowRetry !== undefined ? (body.allowRetry ? 1 : 0) : hw.allow_retry,
    body.allowLateSubmission !== undefined ? (body.allowLateSubmission ? 1 : 0) : hw.allow_late_submission,
    body.shuffleQuestions !== undefined ? (body.shuffleQuestions ? 1 : 0) : hw.shuffle_questions,
    body.shuffleOptions !== undefined ? (body.shuffleOptions ? 1 : 0) : hw.shuffle_options,
    resultVisibility,
    body.showCorrectAnswersAfterClose !== undefined ? (body.showCorrectAnswersAfterClose ? 1 : 0) : hw.show_correct_answers_after_close,
    body.allowResubmission !== undefined ? (body.allowResubmission ? 1 : 0) : hw.allow_resubmission,
    body.allowMultipleFiles !== undefined ? (body.allowMultipleFiles ? 1 : 0) : hw.allow_multiple_files,
    mediaUrlsJson,
    nextTotalPoints,
    now,
    homeworkId
  ).run();

  return jsonResponse({
    success: true,
    homeworkId,
    stagedDraft: false,
    versioned: false,
    publishedVersionId: hw.published_version_id ?? null,
    totalPoints: nextTotalPoints,
    message: 'تم تحديث مسودة الواجب بنجاح',
  });
}

export async function handlePublishHomeworkV2(
  homeworkId: string,
  user: UserContext,
  env: Env,
  request?: Request
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_PUBLISH_HOMEWORK_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  let body: { idempotencyKey?: string; publishReason?: string } = {};
  if (request) {
    try {
      body = await request.json();
    } catch {
      body = {};
    }
  }
  const idempotencyKey =
    request?.headers.get('Idempotency-Key')?.trim() ||
    body.idempotencyKey?.trim() ||
    null;

  if (idempotencyKey) {
    try {
      const cached = await env.DB.prepare(
        `SELECT response_json FROM homework_publish_idempotency
         WHERE homework_id = ? AND idempotency_key = ? LIMIT 1`
      ).bind(homeworkId, idempotencyKey).first<{ response_json: string }>();
      if (cached?.response_json) {
        return jsonResponse({
          ...parseJsonSafe<Record<string, unknown>>(cached.response_json, {}),
          duplicate: true,
          idempotentReplay: true,
        });
      }
    } catch {}
  }

  if (hw.status === 'PUBLISHED' && hw.draft_version_id && request) {
    return handlePublishDraftVersionV2(homeworkId, user, request, env);
  }

  if (hw.status === 'PUBLISHED' && hw.published_version_id) {
    const activeVer = await env.DB.prepare(
      `SELECT version_number FROM homework_versions WHERE id = ? LIMIT 1`
    ).bind(hw.published_version_id).first<{ version_number: number }>();
    return jsonResponse({
      success: true,
      duplicate: true,
      idempotentReplay: true,
      homeworkId,
      status: 'PUBLISHED',
      publishedVersionId: hw.published_version_id,
      versionNumber: activeVer ? Number(activeVer.version_number) : 1,
    });
  }

  if (hw.status !== 'DRAFT') {
    return errorResponse('HOMEWORK_STATUS_CONFLICT', 'لا يمكن نشر الواجب من حالته الحالية.', 409);
  }

  const qRows = (await env.DB.prepare(
    `SELECT * FROM homework_questions WHERE homework_id = ? ORDER BY sort_order ASC`
  ).bind(homeworkId).all<any>()).results || [];

  const kind = String(hw.kind || 'NOTEBOOK').toUpperCase();
  const mediaUrls = parseJsonSafe<string[]>(hw.media_urls, []);

  if ((kind === 'INTERACTIVE' || kind === 'HYBRID') && qRows.length === 0) {
    return errorResponse('EMPTY_QUESTIONS', 'لا يمكن نشر واجب تفاعلي أو هجين بدون أسئلة.', 422);
  }
  if (kind === 'IMAGE' && mediaUrls.length === 0) {
    return errorResponse('EMPTY_MEDIA', 'الواجب المعتمد على الصور يتطلب صورة مرفقة واحدة على الأقل.', 422);
  }

  const verRow = await env.DB.prepare(
    `SELECT COALESCE(MAX(version_number), 0) AS max_ver FROM homework_versions WHERE homework_id = ?`
  ).bind(homeworkId).first<{ max_ver: number }>();

  const versionNumber = Number(verRow?.max_ver || 0) + 1;
  const versionId = generateId('hwv');
  const now = Date.now();
  const totalPoints = qRows.reduce((s, q) => s + Number(q.points || 0), 0);

  if (qRows.length > 0) {
    await env.DB.prepare(
      `UPDATE homework_questions SET version_id = ? WHERE homework_id = ?`
    ).bind(versionId, homeworkId).run();
  }

  const snapshotQuestions = await loadVersionQuestionsForSnapshot(env.DB, homeworkId, versionId);

  const pubRes = await publishHomeworkInternal(env, {
    homeworkId,
    versionId,
    versionNumber,
    title: hw.title,
    details: hw.details ?? null,
    kind,
    dueDate: hw.due_date,
    dueAt: hw.due_at ?? null,
    availableFrom: hw.available_from ?? null,
    durationMinutes: hw.duration_minutes ?? null,
    maxAttempts: Number(hw.max_attempts ?? 1),
    allowRetry: hw.allow_retry === 1 ? 1 : 0,
    allowLateSubmission: hw.allow_late_submission !== 0 ? 1 : 0,
    shuffleQuestions: hw.shuffle_questions !== 0 ? 1 : 0,
    shuffleOptions: hw.shuffle_options !== 0 ? 1 : 0,
    resultVisibility: hw.result_visibility || 'AFTER_REVIEW',
    showCorrectAnswersAfterClose: hw.show_correct_answers_after_close === 1 ? 1 : 0,
    allowResubmission: hw.allow_resubmission !== 0 ? 1 : 0,
    allowMultipleFiles: hw.allow_multiple_files !== 0 ? 1 : 0,
    totalPoints,
    mediaUrls,
    snapshotQuestions,
    groupId: hw.group_id,
    subjectId: hw.subject_id,
    actorId: user.userId,
    now,
    publishReason: body.publishReason?.trim() || 'نشر رسمي للواجب',
    notificationType: 'HOMEWORK_PUBLISHED',
    idempotencyKey,
  });

  if (pubRes.alreadyProcessed && pubRes.cachedResponse) {
    return jsonResponse({ ...pubRes.cachedResponse, duplicate: true, idempotentReplay: true });
  }

  return jsonResponse({
    success: true,
    homeworkId,
    status: 'PUBLISHED',
    publishedVersionId: versionId,
    versionNumber,
    message: 'تم اعتماد ونشر الواجب وإشعار طلبة الشعبة بنجاح',
  });
}

export async function handleTransitionHomeworkStatusV2(
  homeworkId: string,
  targetStatus: 'CLOSED' | 'ARCHIVED',
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT id, group_id, subject_id, title, status FROM homeworks WHERE id = ? LIMIT 1`)
    .bind(homeworkId).first<{ id: string; group_id: string; subject_id: string; title: string; status: string }>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: `ADMIN_${targetStatus}_HOMEWORK_V2`,
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const now = Date.now();
  await env.DB.prepare(`UPDATE homeworks SET status = ?, updated_at = ? WHERE id = ?`)
    .bind(targetStatus, now, homeworkId).run();

  if (targetStatus === 'CLOSED' && hw.status !== 'CLOSED') {
    const classStudents = (await env.DB.prepare(
      `SELECT gm.user_id
       FROM group_members gm
       JOIN users u ON u.id = gm.user_id
       WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
         AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(u.role) IN ('STUDENT', 'MEMBER')`
    ).bind(hw.group_id).all<{ user_id: string }>()).results || [];

    if (classStudents.length > 0) {
      await dispatchHomeworkNotifications(env, {
        userIds: classStudents.map(s => s.user_id),
        type: 'HOMEWORK_CLOSED',
        title: `إغلاق واجب: ${hw.title}`,
        body: 'تم إغلاق استقبال تسليمات هذا الواجب ويمكنك متابعة حالته والنتائج المعتمدة.',
        homeworkId,
        groupId: hw.group_id,
        dedupeKey: `closed_${homeworkId}_${now}`,
        createdAt: now,
      });
    }
  }

  return jsonResponse({
    success: true,
    homeworkId,
    status: targetStatus,
    message: targetStatus === 'CLOSED' ? 'تم إغلاق استقبال تسليمات الواجب' : 'تمت أرشفة الواجب بنجاح',
  });
}

export async function handleSendHomeworkReminderV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT id, group_id, subject_id, title, due_date, status FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<{
    id: string;
    group_id: string;
    subject_id: string;
    title: string;
    due_date: string;
    status: string;
  }>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);
  if (hw.status !== 'PUBLISHED') {
    return errorResponse('HOMEWORK_NOT_PUBLISHED', 'لا يمكن إرسال تذكير لواجب غير منشور.', 409);
  }

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_REMIND_HOMEWORK_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const pendingStudents = (await env.DB.prepare(
    `SELECT gm.user_id
     FROM group_members gm
     JOIN users u ON u.id = gm.user_id
     LEFT JOIN homework_student_progress hsp
       ON hsp.homework_id = ? AND hsp.student_id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
       AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
       AND UPPER(u.role) IN ('STUDENT', 'MEMBER')
       AND (hsp.submitted_at IS NULL OR hsp.status = 'RETURNED')`
  ).bind(homeworkId, hw.group_id).all<{ user_id: string }>()).results || [];

  const now = Date.now();
  const dayKey = new Date(now).toISOString().slice(0, 10);
  await dispatchHomeworkNotifications(env, {
    userIds: pendingStudents.map(s => s.user_id),
    type: 'HOMEWORK_REMINDER',
    title: `تذكير بموعد تسليم: ${hw.title}`,
    body: `يرجى إكمال وتسليم الواجب قبل الموعد المحدد (${hw.due_date}).`,
    homeworkId,
    groupId: hw.group_id,
    dedupeKey: `rem_${dayKey}`,
    createdAt: now,
  });

  return jsonResponse({
    success: true,
    notifiedCount: pendingStudents.length,
    message: `تم إرسال تذكير إلى ${pendingStudents.length} طالب لم يُكملوا التسليم بعد`,
  });
}

export async function handleDeleteHomeworkV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT id, group_id, subject_id FROM homeworks WHERE id = ? LIMIT 1`)
    .bind(homeworkId).first<{ id: string; group_id: string; subject_id: string }>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_DELETE_HOMEWORK_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const counts = await env.DB.prepare(
    `SELECT
       (SELECT COUNT(*) FROM homework_attempts WHERE homework_id = ?) +
       (SELECT COUNT(*) FROM homework_handwritten_submissions WHERE homework_id = ?) AS total`
  ).bind(homeworkId, homeworkId).first<{ total: number }>();

  if (Number(counts?.total || 0) > 0) {
    return errorResponse(
      'HOMEWORK_HAS_SUBMISSIONS',
      'لا يمكن حذف واجب يحتوي على محاولات أو تسليمات للطلبة حفاظاً على السجل؛ استخدم الأرشفة بدلاً من الحذف.',
      409
    );
  }

  await env.DB.prepare(`DELETE FROM homeworks WHERE id = ?`).bind(homeworkId).run();
  return jsonResponse({ success: true, message: 'تم حذف مسودة الواجب بنجاح' });
}

export async function handleGetHomeworkSubmissionsRoster(
  homeworkId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT id, group_id, subject_id, title, kind, status, due_date, due_at, total_points
     FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_VIEW_HOMEWORK_SUBMISSIONS',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  const url = new URL(request.url);
  const statusFilter = url.searchParams.get('status')?.trim().toUpperCase() || '';
  const query = url.searchParams.get('q')?.trim().toLowerCase() || '';
  const page = Math.max(1, parseInt(url.searchParams.get('page') || '1', 10) || 1);
  const pageSize = Math.min(50, Math.max(5, parseInt(url.searchParams.get('pageSize') || '20', 10) || 20));

  const thresholds = await loadGradingThresholds(env.DB, hw.group_id);
  const students = (await env.DB.prepare(
    `SELECT u.id, u.full_name, u.phone_number
     FROM group_members gm
     JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
       AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
       AND UPPER(u.role) IN ('STUDENT', 'MEMBER')
     ORDER BY u.full_name COLLATE NOCASE ASC`
  ).bind(hw.group_id).all<{ id: string; full_name: string; phone_number: string }>()).results || [];

  const progRows = (await env.DB.prepare(
    `SELECT * FROM homework_student_progress WHERE homework_id = ?`
  ).bind(homeworkId).all<any>()).results || [];
  const progByStudent = new Map(progRows.map(p => [p.student_id, p]));

  const hwMediaRows = (await env.DB.prepare(
    `SELECT student_id, COUNT(*) AS cnt
     FROM homework_submission_media
     WHERE homework_id = ?
     GROUP BY student_id`
  ).bind(homeworkId).all<{ student_id: string; cnt: number }>()).results || [];
  const mediaCountMap = new Map(hwMediaRows.map(m => [m.student_id, Number(m.cnt)]));

  const now = Date.now();
  let roster = students.map(s => {
    const p = progByStudent.get(s.id);
    const status = resolveStudentRosterStatus({
      progressStatus: p?.status ?? null,
      hasSubmission: p?.submitted_at != null,
      isGraded: p?.status === 'GRADED' && p?.approved_percentage != null,
      needsReview: p?.status === 'NEEDS_REVIEW' || p?.review_status === 'PENDING_REVIEW',
      isReturned: p?.status === 'RETURNED',
      isLate: p?.is_late === 1,
      dueDate: hw.due_date,
      dueAt: hw.due_at ?? null,
      hwStatus: hw.status,
      now,
    });
    const pct = p?.approved_percentage != null ? Number(p.approved_percentage) : null;
    return {
      studentId: s.id,
      fullName: s.full_name,
      status,
      openedAt: p?.opened_at ?? null,
      startedAt: p?.first_started_at ?? null,
      submittedAt: p?.submitted_at ?? null,
      gradedAt: p?.approved_at ?? null,
      isLate: p?.is_late === 1,
      attemptsUsed: Number(p?.attempts_used ?? 0),
      approvedScore: p?.approved_score != null ? Number(p.approved_score) : null,
      maxScore: p?.max_score != null ? Number(p.max_score) : Number(hw.total_points || 0),
      approvedPercentage: pct,
      gradeTier: classifyGradeTier(pct, thresholds),
      reviewStatus: p?.review_status || 'NONE',
      submissionMediaCount: mediaCountMap.get(s.id) || 0,
    };
  });

  if (query) {
    roster = roster.filter(r => r.fullName.toLowerCase().includes(query));
  }
  if (statusFilter && statusFilter !== 'ALL') {
    roster = roster.filter(r => r.status === statusFilter);
  }

  const totalCount = roster.length;
  const totalPages = Math.max(1, Math.ceil(totalCount / pageSize));
  const clampedPage = Math.min(page, totalPages);
  const items = roster.slice((clampedPage - 1) * pageSize, clampedPage * pageSize);

  return jsonResponse({
    success: true,
    homework: {
      id: hw.id,
      title: hw.title,
      kind: hw.kind,
      status: hw.status,
      dueDate: hw.due_date,
      totalPoints: Number(hw.total_points || 0),
    },
    page: clampedPage,
    pageSize,
    totalCount,
    totalPages,
    submissions: items,
  });
}

export async function handleGetStudentHomeworkSubmissionDetail(
  homeworkId: string,
  studentId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT id, group_id, subject_id, title, kind, status, due_date, total_points
     FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_INSPECT_STUDENT_SUBMISSION',
    targetId: `${homeworkId}:${studentId}`,
  });
  if (!auth.authorized) return auth.response!;

  const student = await env.DB.prepare(
    `SELECT u.id, u.full_name
     FROM group_members gm JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.user_id = ? LIMIT 1`
  ).bind(hw.group_id, studentId).first<{ id: string; full_name: string }>();
  if (!student) return errorResponse('STUDENT_NOT_FOUND', 'الطالب غير موجود في هذه الشعبة', 404);

  const attempts = (await env.DB.prepare(
    `SELECT * FROM homework_attempts WHERE homework_id = ? AND student_id = ? ORDER BY attempt_number DESC`
  ).bind(homeworkId, studentId).all<any>()).results || [];

  const enrichedAttempts = [];
  for (const att of attempts) {
    const answers = (await env.DB.prepare(
      `SELECT ha.*, hq.prompt_text, hq.sort_order, hq.points AS question_points
       FROM homework_answers ha
       JOIN homework_questions hq ON hq.id = ha.question_id
       WHERE ha.attempt_id = ?
       ORDER BY hq.sort_order ASC`
    ).bind(att.id).all<any>()).results || [];

    enrichedAttempts.push({
      id: att.id,
      attemptNumber: Number(att.attempt_number),
      versionId: att.version_id,
      status: att.status,
      startedAt: att.started_at,
      submittedAt: att.submitted_at,
      isLate: att.is_late === 1,
      autoScore: att.auto_score,
      manualScore: att.manual_score,
      finalScore: att.final_score,
      maxScore: att.max_score,
      percentage: att.percentage,
      reviewStatus: att.review_status,
      teacherFeedback: att.teacher_feedback ?? null,
      answers: answers.map(a => ({
        id: a.id,
        questionId: a.question_id,
        questionType: a.question_type,
        promptText: a.prompt_text,
        originalAnswerText: a.original_answer_text,
        normalizedAnswerText: a.normalized_answer_text,
        selectedIds: parseJsonSafe<string[]>(a.selected_ids_json, []),
        answerPayload: parseJsonSafe(a.answer_payload_json, null),
        similarityScore: a.similarity_score,
        autoDecision: a.auto_decision,
        decisionReason: a.decision_reason,
        autoScore: a.auto_score,
        awardedScore: a.awarded_score,
        maxScore: a.max_score,
        needsReview: a.needs_review === 1,
        reviewNote: a.review_note ?? null,
        matchedAlternateText: a.matched_alternate_text ?? null,
        matchedKeywords: parseJsonSafe<string[]>(a.matched_keywords_json, []),
        achievedPoints: parseJsonSafe<string[]>(a.achieved_points_json, []),
        missingPoints: parseJsonSafe<string[]>(a.missing_points_json, []),
        hasSemanticConflict: a.has_semantic_conflict === 1,
        isTeacherLocked: a.is_teacher_locked === 1,
      })),
    });
  }

  const handwrittenSubmissions = (await env.DB.prepare(
    `SELECT * FROM homework_handwritten_submissions
     WHERE homework_id = ? AND student_id = ?
     ORDER BY submission_number DESC`
  ).bind(homeworkId, studentId).all<any>()).results || [];

  const enrichedNotebook = [];
  for (const sub of handwrittenSubmissions) {
    const pages = (await env.DB.prepare(
      `SELECT id, media_id, url, page_order, mime_type, file_size
       FROM homework_submission_media
       WHERE submission_id = ?
       ORDER BY page_order ASC`
    ).bind(sub.id).all<any>()).results || [];

    enrichedNotebook.push({
      id: sub.id,
      versionId: sub.version_id ?? null,
      submissionNumber: Number(sub.submission_number),
      status: sub.status,
      studentNote: sub.student_note ?? null,
      isLate: sub.is_late === 1,
      submittedAt: sub.submitted_at,
      maxScore: sub.max_score,
      awardedScore: sub.awarded_score,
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

  const reviews = (await env.DB.prepare(
    `SELECT * FROM homework_reviews
     WHERE homework_id = ? AND student_id = ?
     ORDER BY created_at DESC`
  ).bind(homeworkId, studentId).all<any>()).results || [];

  return jsonResponse({
    success: true,
    homework: {
      id: hw.id,
      title: hw.title,
      kind: hw.kind,
      status: hw.status,
      dueDate: hw.due_date,
      totalPoints: Number(hw.total_points || 0),
    },
    student: {
      studentId: student.id,
      fullName: student.full_name,
    },
    attempts: enrichedAttempts,
    handwrittenSubmissions: enrichedNotebook,
    reviews: reviews.map(r => ({
      id: r.id,
      action: r.action,
      previousScore: r.previous_score,
      newScore: r.new_score,
      feedback: r.feedback,
      reason: r.reason,
      reviewerId: r.reviewer_id,
      reviewerRole: r.reviewer_role,
      createdAt: r.created_at,
    })),
  });
}

export async function handleReviewStudentSubmission(
  homeworkId: string,
  studentId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT id, group_id, subject_id, title, total_points FROM homeworks WHERE id = ? LIMIT 1`
  ).bind(homeworkId).first<{ id: string; group_id: string; subject_id: string; title: string; total_points: number }>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_REVIEW_HOMEWORK_SUBMISSION',
    targetId: `${homeworkId}:${studentId}`,
  });
  if (!auth.authorized) return auth.response!;

  let body: {
    action?: string; // APPROVE, RETURN_FOR_REVISION (or RETURN), OVERRIDE_GRADE, ADD_NOTE
    attemptId?: string | null;
    submissionId?: string | null;
    awardedScore?: number | null;
    maxScore?: number | null;
    feedback?: string | null;
    reason?: string | null;
    pagesToRetake?: number[] | null;
    answerOverrides?: Array<{
      answerId: string;
      awardedScore: number;
      decision?: string;
      isAccepted?: boolean;
      isTeacherLocked?: boolean;
      note?: string;
      reviewNote?: string;
    }>;
  };
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة بيانات المراجعة غير صالحة');
  }

  let action = (body.action || 'APPROVE').trim().toUpperCase();
  if (action === 'RETURN') action = 'RETURN_FOR_REVISION';
  if (!['APPROVE', 'RETURN_FOR_REVISION', 'OVERRIDE_GRADE', 'ADD_NOTE'].includes(action)) {
    return errorResponse('INVALID_REVIEW_ACTION', 'إجراء المراجعة غير مدعوم.');
  }

  if (typeof body.awardedScore === 'number' && (!Number.isFinite(body.awardedScore) || body.awardedScore < 0)) {
    return errorResponse('INVALID_SCORE', 'الدرجة لا يمكن أن تكون قيمة سالبة أو غير رقمية.', 422);
  }

  const now = Date.now();
  const existingProgress = await env.DB.prepare(
    `SELECT approved_score, max_score FROM homework_student_progress
     WHERE homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(homeworkId, studentId).first<{ approved_score: number | null; max_score: number | null }>();

  let finalScore: number | null = existingProgress?.approved_score ?? null;
  let maxScore: number = Number(body.maxScore ?? existingProgress?.max_score ?? hw.total_points ?? 100);
  if (!Number.isFinite(maxScore) || maxScore <= 0) maxScore = 100;

  if (typeof body.awardedScore === 'number' && body.awardedScore > maxScore) {
    return errorResponse('INVALID_SCORE', `الدرجة (${body.awardedScore}) تتجاوز الدرجة القصوى (${maxScore}).`, 422);
  }

  if (body.attemptId) {
    const attempt = await env.DB.prepare(
      `SELECT * FROM homework_attempts WHERE id = ? AND homework_id = ? AND student_id = ? LIMIT 1`
    ).bind(body.attemptId, homeworkId, studentId).first<any>();
    if (!attempt) return errorResponse('ATTEMPT_NOT_FOUND', 'المحاولة المحددة غير موجودة', 404);

    maxScore = Number(attempt.max_score || hw.total_points || maxScore);

    if (Array.isArray(body.answerOverrides)) {
      for (const ov of body.answerOverrides) {
        const ans = await env.DB.prepare(
          `SELECT id, awarded_score, max_score FROM homework_answers WHERE id = ? AND attempt_id = ? LIMIT 1`
        ).bind(ov.answerId, attempt.id).first<{ id: string; awarded_score: number | null; max_score: number }>();
        if (!ans) continue;

        const ansMax = Number(ans.max_score || 999);
        const requestedAnsScore = Number(ov.awardedScore);
        if (!Number.isFinite(requestedAnsScore) || requestedAnsScore < 0 || requestedAnsScore > ansMax) {
          return errorResponse('INVALID_ANSWER_SCORE', `درجة السؤال يجب أن تكون بين 0 و ${ansMax}.`, 422);
        }

        const noteText = (ov.note ?? ov.reviewNote)?.trim() || null;
        const lockFlag = ov.isTeacherLocked === false ? 0 : 1;
        const decisionText = ov.decision || (ov.isAccepted === true
          ? 'TEACHER_ACCEPTED'
          : ov.isAccepted === false
            ? 'TEACHER_REJECTED'
            : 'TEACHER_OVERRIDE');

        await env.DB.prepare(
          `UPDATE homework_answers
           SET awarded_score = ?, needs_review = 0, reviewed_by = ?, reviewed_at = ?,
               review_note = ?, is_teacher_locked = ?, updated_at = ?
           WHERE id = ?`
        ).bind(requestedAnsScore, user.userId, now, noteText, lockFlag, now, ans.id).run();

        await env.DB.prepare(
          `INSERT INTO homework_answer_reviews (
             id, answer_id, attempt_id, reviewer_id, previous_score, new_score, decision, note, created_at
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`
        ).bind(
          generateId('har'),
          ans.id,
          attempt.id,
          user.userId,
          ans.awarded_score,
          requestedAnsScore,
          decisionText,
          noteText,
          now
        ).run();
      }
    }

    if (action === 'RETURN_FOR_REVISION') {
      await env.DB.prepare(
        `UPDATE homework_attempts
         SET status = 'RETURNED', review_status = 'RETURNED', teacher_feedback = ?, graded_by = ?, graded_at = ?, updated_at = ?
         WHERE id = ?`
      ).bind(body.feedback?.trim() || body.reason?.trim() || null, user.userId, now, now, attempt.id).run();
      finalScore = null;
    } else if (action !== 'ADD_NOTE') {
      const sumRow = await env.DB.prepare(
        `SELECT SUM(COALESCE(awarded_score, 0)) AS total_awarded FROM homework_answers WHERE attempt_id = ?`
      ).bind(attempt.id).first<{ total_awarded: number | null }>();
      const computedSum = Number((sumRow?.total_awarded ?? attempt.auto_score ?? 0).toFixed(2));
      const nextScore = typeof body.awardedScore === 'number' && Number.isFinite(body.awardedScore)
        ? Math.max(0, Math.min(maxScore, Number(body.awardedScore)))
        : Math.min(maxScore, computedSum);
      const pct = maxScore > 0 ? Number(((nextScore / maxScore) * 100).toFixed(1)) : 0;

      await env.DB.prepare(
        `UPDATE homework_answers SET needs_review = 0, is_teacher_locked = 1 WHERE attempt_id = ?`
      ).bind(attempt.id).run();

      await env.DB.prepare(
        `UPDATE homework_attempts
         SET manual_score = ?, final_score = ?, percentage = ?, status = 'GRADED',
             review_status = 'APPROVED', grading_status = 'TEACHER_GRADED',
             teacher_feedback = COALESCE(?, teacher_feedback),
             graded_by = ?, graded_at = ?, updated_at = ?
         WHERE id = ?`
      ).bind(
        nextScore,
        nextScore,
        pct,
        body.feedback?.trim() || null,
        user.userId,
        now,
        now,
        attempt.id
      ).run();
      finalScore = nextScore;
    }
  } else if (body.submissionId) {
    const sub = await env.DB.prepare(
      `SELECT * FROM homework_handwritten_submissions WHERE id = ? AND homework_id = ? AND student_id = ? LIMIT 1`
    ).bind(body.submissionId, homeworkId, studentId).first<any>();
    if (!sub) return errorResponse('SUBMISSION_NOT_FOUND', 'تسليم الدفتر المحدد غير موجود', 404);

    if (action === 'RETURN_FOR_REVISION') {
      const reason = body.reason?.trim() || body.feedback?.trim() || 'يرجى إعادة تصوير الصفحات وتصحيح الحل.';
      const cleanPagesToRetake = Array.isArray(body.pagesToRetake)
        ? Array.from(new Set(body.pagesToRetake.map(Number).filter(n => Number.isInteger(n) && n > 0)))
        : [];
      const pagesJson = cleanPagesToRetake.length > 0 ? JSON.stringify(cleanPagesToRetake) : null;
      await env.DB.prepare(
        `UPDATE homework_handwritten_submissions
         SET status = 'RETURNED', returned_reason = ?, teacher_feedback = ?,
             pages_to_retake_json = ?, reviewed_by = ?, reviewed_at = ?, updated_at = ?
         WHERE id = ?`
      ).bind(reason, body.feedback?.trim() || reason, pagesJson, user.userId, now, now, sub.id).run();
      finalScore = null;
    } else if (action !== 'ADD_NOTE') {
      if (typeof body.awardedScore !== 'number' || !Number.isFinite(body.awardedScore) || body.awardedScore < 0 || body.awardedScore > maxScore) {
        return errorResponse('INVALID_SCORE', `يرجى إدخال درجة صالحة بين 0 و ${maxScore} لاعتماد تسليم الدفتر.`, 422);
      }
      const nextScore = Number(body.awardedScore);
      await env.DB.prepare(
        `UPDATE homework_handwritten_submissions
         SET status = 'GRADED', max_score = ?, awarded_score = ?, teacher_feedback = ?,
             reviewed_by = ?, reviewed_at = ?, updated_at = ?
         WHERE id = ?`
      ).bind(maxScore, nextScore, body.feedback?.trim() || null, user.userId, now, now, sub.id).run();
      finalScore = nextScore;
    } else if (body.feedback) {
      await env.DB.prepare(
        `UPDATE homework_handwritten_submissions SET teacher_feedback = ?, reviewed_by = ?, updated_at = ? WHERE id = ?`
      ).bind(body.feedback.trim(), user.userId, now, sub.id).run();
    }
  } else {
    return errorResponse('REVIEW_TARGET_REQUIRED', 'يرجى تحديد معرّف المحاولة أو تسليم الدفتر المطلوب مراجعته.');
  }

  const nextPct = finalScore !== null && maxScore > 0 ? Number(((finalScore / maxScore) * 100).toFixed(1)) : null;
  if (action === 'RETURN_FOR_REVISION') {
    await env.DB.prepare(
      `INSERT INTO homework_student_progress (
         homework_id, student_id, group_id, status, review_status,
         approved_score, max_score, approved_percentage, updated_at
       ) VALUES (?, ?, ?, 'RETURNED', 'RETURNED', NULL, ?, NULL, ?)
       ON CONFLICT(homework_id, student_id) DO UPDATE SET
         status = 'RETURNED',
         review_status = 'RETURNED',
         approved_score = NULL,
         approved_percentage = NULL,
         updated_at = excluded.updated_at`
    ).bind(homeworkId, studentId, hw.group_id, maxScore, now).run();
  } else if (action !== 'ADD_NOTE' && finalScore !== null) {
    await env.DB.prepare(
      `INSERT INTO homework_student_progress (
         homework_id, student_id, group_id, status, approved_at, approved_score,
         max_score, approved_percentage, review_status, updated_at
       ) VALUES (?, ?, ?, 'GRADED', ?, ?, ?, ?, 'APPROVED', ?)
       ON CONFLICT(homework_id, student_id) DO UPDATE SET
         status = 'GRADED',
         approved_at = excluded.approved_at,
         approved_score = excluded.approved_score,
         max_score = excluded.max_score,
         approved_percentage = excluded.approved_percentage,
         review_status = 'APPROVED',
         updated_at = excluded.updated_at`
    ).bind(homeworkId, studentId, hw.group_id, now, finalScore, maxScore, nextPct, now).run();
  }

  await env.DB.prepare(
    `INSERT INTO homework_reviews (
       id, homework_id, student_id, attempt_id, submission_id, reviewer_id, reviewer_role,
       action, previous_score, new_score, feedback, reason, created_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  ).bind(
    generateId('hwrv'),
    homeworkId,
    studentId,
    body.attemptId ?? null,
    body.submissionId ?? null,
    user.userId,
    auth.actorRole,
    action,
    existingProgress?.approved_score ?? null,
    finalScore,
    body.feedback?.trim() || null,
    body.reason?.trim() || null,
    now
  ).run();

  const notifType = action === 'RETURN_FOR_REVISION'
    ? 'HOMEWORK_RETURNED'
    : action === 'ADD_NOTE'
      ? 'HOMEWORK_TEACHER_NOTE'
      : 'HOMEWORK_GRADED';
  const notifTitle = action === 'RETURN_FOR_REVISION'
    ? `إعادة واجب للمراجعة: ${hw.title}`
    : action === 'ADD_NOTE'
      ? `ملاحظة من المعلم على: ${hw.title}`
      : `تم اعتماد درجتك في: ${hw.title}`;
  const notifBody = action === 'RETURN_FOR_REVISION'
    ? (body.reason?.trim() || body.feedback?.trim() || 'طلب المعلم تعديل وإعادة تسليم الواجب.')
    : action === 'ADD_NOTE'
      ? (body.feedback?.trim() || 'أضاف المعلم ملاحظة جديدة.')
      : `حصلت على ${finalScore} / ${maxScore} (${nextPct}%).`;

  await dispatchHomeworkNotifications(env, {
    userIds: [studentId],
    type: notifType,
    title: notifTitle,
    body: notifBody,
    homeworkId,
    groupId: hw.group_id,
    dedupeKey: `rev_${action}_${now}`,
    createdAt: now,
  });

  return jsonResponse({
    success: true,
    action,
    approvedScore: finalScore,
    maxScore,
    approvedPercentage: nextPct,
    message: action === 'RETURN_FOR_REVISION'
      ? 'تمت إعادة الواجب للطالب مع توضيح المطلوب'
      : 'تم حفظ التقييم وإشعار الطالب بنجاح',
  });
}
