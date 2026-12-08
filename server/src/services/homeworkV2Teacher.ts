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
import { classifyGradeTier, loadGradingThresholds, resolveStudentRosterStatus } from './homeworkAnalytics';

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

export async function validateAndPersistQuestions(params: {
  db: D1Database;
  user: UserContext;
  homeworkId: string;
  versionId: string;
  subjectId: string;
  questions: QuestionInput[];
  replaceExistingInDraft: boolean;
}): Promise<{ ok: true; totalPoints: number; snapshotQuestions: unknown[] } | { ok: false; response: Response }> {
  const { db, user, homeworkId, versionId, subjectId, questions, replaceExistingInDraft } = params;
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
    await db.prepare(`DELETE FROM homework_questions WHERE homework_id = ?`).bind(homeworkId).run();
  }

  const stmts: D1PreparedStatement[] = [];
  let totalPoints = 0;
  const snapshotQuestions: unknown[] = [];

  for (let idx = 0; idx < questions.length; idx++) {
    const q = questions[idx];
    const qType = (q.questionType || '').trim().toUpperCase();
    const questionId = replaceExistingInDraft && q.id?.trim() ? q.id.trim() : generateId('hwq');
    const sortOrder = q.sortOrder ?? idx + 1;
    const points = Number(q.points ?? 1);
    totalPoints += points;
    const configJson = JSON.stringify(q.config || {});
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
      const optId = replaceExistingInDraft && opt.id?.trim() ? opt.id.trim() : generateId('hwopt');
      const optKey = opt.optionKey?.trim() || `opt_${optIdx + 1}`;
      const optText = (opt.optionText || '').trim();
      const rightText = opt.rightText?.trim() || null;
      const rightId = qType === 'MATCHING'
        ? (replaceExistingInDraft && opt.rightId?.trim() ? opt.rightId.trim() : generateId('hwr'))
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

    // Build canonical key JSON strictly stored server-side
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
        q.answerKey?.rubricPoints ? JSON.stringify(q.answerKey.rubricPoints) : null,
        q.answerKey?.acceptedAlternates ? JSON.stringify(q.answerKey.acceptedAlternates) : null,
        q.answerKey?.explanationText?.trim() || null,
        now
      )
    );

    snapshotQuestions.push({
      id: questionId,
      sortOrder,
      questionType: qType,
      promptText: q.promptText!.trim(),
      points,
      options: preparedOptions.map(o => ({ id: o.id, optionKey: o.optionKey, optionText: o.optionText })),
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
           (SELECT COUNT(*) FROM group_members gm JOIN users u ON u.id = gm.user_id WHERE gm.group_id = h.group_id AND gm.status = 'ACTIVE' AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE' AND UPPER(u.role) IN ('STUDENT', 'MEMBER')) AS target_students_count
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
    let mediaUrls: string[] = [];
    try {
      if (typeof r.media_urls === 'string' && r.media_urls.trim()) mediaUrls = JSON.parse(r.media_urls);
    } catch {}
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
      questionsCount: Number(r.questions_count ?? 0),
      submittedCount: Number(r.submitted_count ?? 0),
      pendingReviewCount: Number(r.pending_review_count ?? 0),
      targetStudentsCount: Number(r.target_students_count ?? 0),
      mediaUrls,
      publishedVersionId: r.published_version_id ?? null,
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

  const hwId = body.id?.trim() || generateId('hw');
  const existing = await env.DB.prepare(`SELECT id FROM homeworks WHERE id = ? LIMIT 1`).bind(hwId).first();
  if (existing) {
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
    await publishHomeworkInternal(env.DB, {
      homeworkId: hwId,
      versionId,
      versionNumber: 1,
      title,
      details: body.details?.trim() || null,
      kind,
      dueDate,
      dueAt: body.dueAt ?? null,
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
      snapshotQuestions,
      groupId,
      subjectId,
      actorId: user.userId,
      now,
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
    message: requestedPublish ? 'تم نشر الواجب للشعبة بنجاح' : 'تم حفظ مسودة الواجب بنجاح',
  }, 201);
}

async function publishHomeworkInternal(
  db: D1Database,
  data: {
    homeworkId: string;
    versionId: string;
    versionNumber: number;
    title: string;
    details: string | null;
    kind: string;
    dueDate: string;
    dueAt: number | null;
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
    snapshotQuestions: unknown[];
    groupId: string;
    subjectId: string;
    actorId: string;
    now: number;
  }
): Promise<void> {
  await db.prepare(
    `INSERT INTO homework_versions (
       id, homework_id, version_number, title, details, kind, due_date, due_at,
       duration_minutes, max_attempts, allow_retry, allow_late_submission,
       shuffle_questions, shuffle_options, result_visibility, show_correct_answers_after_close,
       allow_resubmission, allow_multiple_files, total_points, snapshot_json, created_by, created_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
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
    JSON.stringify({ questions: data.snapshotQuestions }),
    data.actorId,
    data.now
  ).run();

  await db.prepare(
    `UPDATE homeworks
     SET status = 'PUBLISHED',
         is_official = 1,
         total_points = ?,
         published_at = COALESCE(published_at, ?),
         published_version_id = ?,
         updated_at = ?
     WHERE id = ?`
  ).bind(data.totalPoints, data.now, data.versionId, data.now, data.homeworkId).run();

  // Notify active students in that class idempotently
  const studentRows = (await db.prepare(
    `SELECT gm.user_id
     FROM group_members gm
     JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
       AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
       AND UPPER(u.role) IN ('STUDENT', 'MEMBER')`
  ).bind(data.groupId).all<{ user_id: string }>()).results || [];

  await dispatchHomeworkNotifications(db, {
    userIds: studentRows.map(r => r.user_id),
    type: 'HOMEWORK_PUBLISHED',
    title: `واجب جديد: ${data.title}`,
    body: `أصدر المعلم واجباً جديداً موعد تسليمه ${data.dueDate}.`,
    homeworkId: data.homeworkId,
    groupId: data.groupId,
    dedupeKey: `pub_${data.versionId}`,
    createdAt: data.now,
  });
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

  const activeVersionId = hw.published_version_id;
  const qRows = (await env.DB.prepare(
    `SELECT * FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, activeVersionId || null, activeVersionId || null).all<any>()).results || [];

  const questions = [];
  for (const q of qRows) {
    const opts = (await env.DB.prepare(
      `SELECT * FROM homework_question_options WHERE question_id = ? ORDER BY sort_order ASC`
    ).bind(q.id).all<any>()).results || [];
    const keyRow = await env.DB.prepare(
      `SELECT * FROM homework_question_keys WHERE question_id = ? LIMIT 1`
    ).bind(q.id).first<any>();

    questions.push({
      id: q.id,
      versionId: q.version_id,
      sortOrder: Number(q.sort_order),
      questionType: q.question_type,
      promptText: q.prompt_text,
      promptMediaUrl: q.prompt_media_url ?? null,
      hintText: q.hint_text ?? null,
      points: Number(q.points),
      isRequired: q.is_required !== 0,
      config: q.config_json ? JSON.parse(q.config_json) : {},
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
            key: JSON.parse(keyRow.key_json),
            rubricPoints: keyRow.rubric_points_json ? JSON.parse(keyRow.rubric_points_json) : [],
            acceptedAlternates: keyRow.accepted_alternates_json ? JSON.parse(keyRow.accepted_alternates_json) : [],
            explanationText: keyRow.explanation_text ?? null,
          }
        : null,
    });
  }

  let mediaUrls: string[] = [];
  try {
    if (typeof hw.media_urls === 'string' && hw.media_urls.trim()) mediaUrls = JSON.parse(hw.media_urls);
  } catch {}

  const attemptsCountRow = await env.DB.prepare(
    `SELECT COUNT(*) AS cnt FROM homework_attempts WHERE homework_id = ?`
  ).bind(homeworkId).first<{ cnt: number }>();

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
      publishedVersionId: hw.published_version_id ?? null,
      attemptsCount: Number(attemptsCountRow?.cnt || 0),
      allowedQuestionTypes: getAllowedQuestionTypesForSubject(hw.subject_id),
    },
    questions,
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

  const existingActivity = await env.DB.prepare(
    `SELECT
       (SELECT COUNT(*) FROM homework_attempts WHERE homework_id = ?) +
       (SELECT COUNT(*) FROM homework_handwritten_submissions WHERE homework_id = ?) AS total`
  ).bind(homeworkId, homeworkId).first<{ total: number }>();
  const hasStudentActivity = Number(existingActivity?.total || 0) > 0;

  let nextVersionId = hw.published_version_id || generateId('hwv');
  let nextTotalPoints = Number(hw.total_points || 0);

  if (Array.isArray(body.questions)) {
    const versionTarget = hasStudentActivity ? generateId('hwv') : nextVersionId;
    const persisted = await validateAndPersistQuestions({
      db: env.DB,
      user,
      homeworkId,
      versionId: versionTarget,
      subjectId: hw.subject_id,
      questions: body.questions,
      replaceExistingInDraft: !hasStudentActivity,
    });
    if (!persisted.ok) return persisted.response;
    nextTotalPoints = persisted.totalPoints;

    if (hasStudentActivity && hw.status === 'PUBLISHED') {
      const verRow = await env.DB.prepare(
        `SELECT COALESCE(MAX(version_number), 0) AS max_ver FROM homework_versions WHERE homework_id = ?`
      ).bind(homeworkId).first<{ max_ver: number }>();
      const nextVerNum = Number(verRow?.max_ver || 0) + 1;
      await env.DB.prepare(
        `INSERT INTO homework_versions (
           id, homework_id, version_number, title, details, kind, due_date, due_at,
           duration_minutes, max_attempts, allow_retry, allow_late_submission,
           shuffle_questions, shuffle_options, result_visibility, show_correct_answers_after_close,
           allow_resubmission, allow_multiple_files, total_points, snapshot_json, created_by, created_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        versionTarget,
        homeworkId,
        nextVerNum,
        title,
        details,
        kind,
        dueDate,
        body.dueAt ?? hw.due_at ?? null,
        body.durationMinutes ?? hw.duration_minutes ?? null,
        Number(body.maxAttempts ?? hw.max_attempts ?? 1),
        body.allowRetry !== undefined ? (body.allowRetry ? 1 : 0) : hw.allow_retry,
        body.allowLateSubmission !== undefined ? (body.allowLateSubmission ? 1 : 0) : hw.allow_late_submission,
        body.shuffleQuestions !== undefined ? (body.shuffleQuestions ? 1 : 0) : hw.shuffle_questions,
        body.shuffleOptions !== undefined ? (body.shuffleOptions ? 1 : 0) : hw.shuffle_options,
        resultVisibility,
        body.showCorrectAnswersAfterClose !== undefined ? (body.showCorrectAnswersAfterClose ? 1 : 0) : hw.show_correct_answers_after_close,
        body.allowResubmission !== undefined ? (body.allowResubmission ? 1 : 0) : hw.allow_resubmission,
        body.allowMultipleFiles !== undefined ? (body.allowMultipleFiles ? 1 : 0) : hw.allow_multiple_files,
        nextTotalPoints,
        JSON.stringify({ questions: persisted.snapshotQuestions }),
        user.userId,
        now
      ).run();
      nextVersionId = versionTarget;
    }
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
     SET title = ?, details = ?, due_date = ?, due_at = ?, kind = ?,
         duration_minutes = ?, max_attempts = ?, allow_retry = ?,
         allow_late_submission = ?, shuffle_questions = ?, shuffle_options = ?,
         result_visibility = ?, show_correct_answers_after_close = ?,
         allow_resubmission = ?, allow_multiple_files = ?,
         media_urls = ?, total_points = ?,
         published_version_id = CASE WHEN status = 'PUBLISHED' THEN ? ELSE published_version_id END,
         updated_at = ?
     WHERE id = ?`
  ).bind(
    title,
    details,
    dueDate,
    body.dueAt !== undefined ? body.dueAt : hw.due_at,
    kind,
    body.durationMinutes !== undefined ? body.durationMinutes : hw.duration_minutes,
    Number(body.maxAttempts ?? hw.max_attempts ?? 1),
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
    nextVersionId,
    now,
    homeworkId
  ).run();

  if (hw.status === 'PUBLISHED' && (dueDate !== hw.due_date || details !== hw.details || title !== hw.title)) {
    const studentRows = (await env.DB.prepare(
      `SELECT gm.user_id FROM group_members gm JOIN users u ON u.id = gm.user_id
       WHERE gm.group_id = ? AND gm.status = 'ACTIVE' AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(u.role) IN ('STUDENT', 'MEMBER')`
    ).bind(hw.group_id).all<{ user_id: string }>()).results || [];
    await dispatchHomeworkNotifications(env.DB, {
      userIds: studentRows.map(s => s.user_id),
      type: 'HOMEWORK_UPDATED',
      title: `تحديث على الواجب: ${title}`,
      body: `تم تعديل موعد التسليم أو تعليمات الواجب (الموعد الجديد: ${dueDate}).`,
      homeworkId,
      groupId: hw.group_id,
      dedupeKey: `upd_${now}`,
      createdAt: now,
    });
  }

  return jsonResponse({
    success: true,
    homeworkId,
    versioned: hasStudentActivity,
    publishedVersionId: nextVersionId,
    totalPoints: nextTotalPoints,
    message: hasStudentActivity
      ? 'تم حفظ التعديلات كإصدار جديد دون التأثير على محاولات ودرجات الطلبة السابقة'
      : 'تم تحديث الواجب بنجاح',
  });
}

export async function handlePublishHomeworkV2(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(`SELECT * FROM homeworks WHERE id = ? LIMIT 1`).bind(homeworkId).first<any>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_PUBLISH_HOMEWORK_V2',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  if (hw.status === 'PUBLISHED' && hw.published_version_id) {
    return jsonResponse({ success: true, duplicate: true, homeworkId, status: 'PUBLISHED', publishedVersionId: hw.published_version_id });
  }
  if (hw.status !== 'DRAFT') {
    return errorResponse('HOMEWORK_STATUS_CONFLICT', 'لا يمكن نشر الواجب من حالته الحالية.', 409);
  }

  const qRows = (await env.DB.prepare(
    `SELECT * FROM homework_questions WHERE homework_id = ? ORDER BY sort_order ASC`
  ).bind(homeworkId).all<any>()).results || [];

  const kind = String(hw.kind || 'NOTEBOOK').toUpperCase();
  let mediaUrls: string[] = [];
  try {
    if (typeof hw.media_urls === 'string' && hw.media_urls.trim()) mediaUrls = JSON.parse(hw.media_urls);
  } catch {}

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
      `UPDATE homework_questions SET version_id = ? WHERE homework_id = ? AND version_id IS NULL`
    ).bind(versionId, homeworkId).run();
  }

  await publishHomeworkInternal(env.DB, {
    homeworkId,
    versionId,
    versionNumber,
    title: hw.title,
    details: hw.details ?? null,
    kind,
    dueDate: hw.due_date,
    dueAt: hw.due_at ?? null,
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
    snapshotQuestions: qRows.map(q => ({
      id: q.id,
      sortOrder: q.sort_order,
      questionType: q.question_type,
      promptText: q.prompt_text,
      points: Number(q.points),
    })),
    groupId: hw.group_id,
    subjectId: hw.subject_id,
    actorId: user.userId,
    now,
  });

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
  const hw = await env.DB.prepare(`SELECT id, group_id, subject_id FROM homeworks WHERE id = ? LIMIT 1`)
    .bind(homeworkId).first<{ id: string; group_id: string; subject_id: string }>();
  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: `ADMIN_${targetStatus}_HOMEWORK_V2`,
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  await env.DB.prepare(`UPDATE homeworks SET status = ?, updated_at = ? WHERE id = ?`)
    .bind(targetStatus, Date.now(), homeworkId).run();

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
  await dispatchHomeworkNotifications(env.DB, {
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
        selectedIds: a.selected_ids_json ? JSON.parse(a.selected_ids_json) : [],
        answerPayload: a.answer_payload_json ? JSON.parse(a.answer_payload_json) : null,
        similarityScore: a.similarity_score,
        autoDecision: a.auto_decision,
        decisionReason: a.decision_reason,
        autoScore: a.auto_score,
        awardedScore: a.awarded_score,
        maxScore: a.max_score,
        needsReview: a.needs_review === 1,
        reviewNote: a.review_note ?? null,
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
      submissionNumber: Number(sub.submission_number),
      status: sub.status,
      studentNote: sub.student_note ?? null,
      isLate: sub.is_late === 1,
      submittedAt: sub.submitted_at,
      maxScore: sub.max_score,
      awardedScore: sub.awarded_score,
      teacherFeedback: sub.teacher_feedback ?? null,
      returnedReason: sub.returned_reason ?? null,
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
    action?: string; // APPROVE, RETURN_FOR_REVISION, OVERRIDE_GRADE, ADD_NOTE
    attemptId?: string | null;
    submissionId?: string | null;
    awardedScore?: number | null;
    maxScore?: number | null;
    feedback?: string | null;
    reason?: string | null;
    answerOverrides?: Array<{
      answerId: string;
      awardedScore: number;
      decision?: string;
      note?: string;
    }>;
  };
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة بيانات المراجعة غير صالحة');
  }

  const action = (body.action || 'APPROVE').trim().toUpperCase();
  if (!['APPROVE', 'RETURN_FOR_REVISION', 'OVERRIDE_GRADE', 'ADD_NOTE'].includes(action)) {
    return errorResponse('INVALID_REVIEW_ACTION', 'إجراء المراجعة غير مدعوم.');
  }

  const now = Date.now();
  const existingProgress = await env.DB.prepare(
    `SELECT approved_score, max_score FROM homework_student_progress
     WHERE homework_id = ? AND student_id = ? LIMIT 1`
  ).bind(homeworkId, studentId).first<{ approved_score: number | null; max_score: number | null }>();

  let finalScore: number | null = existingProgress?.approved_score ?? null;
  let maxScore: number = Number(body.maxScore ?? existingProgress?.max_score ?? hw.total_points ?? 100);
  if (!Number.isFinite(maxScore) || maxScore <= 0) maxScore = 100;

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

        const clamped = Math.max(0, Math.min(Number(ans.max_score || 999), Number(ov.awardedScore)));
        await env.DB.prepare(
          `UPDATE homework_answers
           SET awarded_score = ?, needs_review = 0, reviewed_by = ?, reviewed_at = ?, review_note = ?, updated_at = ?
           WHERE id = ?`
        ).bind(clamped, user.userId, now, ov.note?.trim() || null, now, ans.id).run();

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
          clamped,
          ov.decision || 'TEACHER_OVERRIDE',
          ov.note?.trim() || null,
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
        : computedSum;
      const pct = maxScore > 0 ? Number(((nextScore / maxScore) * 100).toFixed(1)) : 0;

      await env.DB.prepare(
        `UPDATE homework_answers SET needs_review = 0 WHERE attempt_id = ?`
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
      await env.DB.prepare(
        `UPDATE homework_handwritten_submissions
         SET status = 'RETURNED', returned_reason = ?, teacher_feedback = ?, reviewed_by = ?, reviewed_at = ?, updated_at = ?
         WHERE id = ?`
      ).bind(reason, body.feedback?.trim() || reason, user.userId, now, now, sub.id).run();
      finalScore = null;
    } else if (action !== 'ADD_NOTE') {
      if (typeof body.awardedScore !== 'number' || !Number.isFinite(body.awardedScore) || body.awardedScore < 0) {
        return errorResponse('INVALID_SCORE', 'يرجى إدخال درجة صالحة لاعتماد تسليم الدفتر.', 422);
      }
      const nextScore = Math.min(maxScore, Number(body.awardedScore));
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

  await dispatchHomeworkNotifications(env.DB, {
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
