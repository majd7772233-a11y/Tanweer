import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { validateArabicFullName, isValidGradeSection } from '../lib/validation';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role, normalizeRole } from '../lib/roles';

type ProfileSnapshot = {
  fullName: string;
  gradeId: number;
  sectionId: string;
};
type ProfileProposal = Partial<ProfileSnapshot>;
type ProfileRequestRow = {
  id: string;
  requester_id: string;
  group_id: string | null;
  request_type: 'PERSONAL_PROFILE' | 'ACADEMIC_TRANSFER';
  current_values_json: string;
  proposed_values_json: string;
  reason: string;
  assigned_teacher_id: string | null;
  escalation_reason: string | null;
  status: string;
  final_note: string | null;
  created_at: number;
  updated_at: number;
};

function parseObject(value: string): Record<string, unknown> {
  try {
    const parsed = JSON.parse(value);
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function boundedText(value: unknown, min: number, max: number): value is string {
  return typeof value === 'string' && value.trim().length >= min && value.trim().length <= max;
}

function mapRequest(row: ProfileRequestRow, approvals: any[] = []) {
  return {
    id: row.id,
    requesterId: row.requester_id,
    groupId: row.group_id,
    requestType: row.request_type,
    currentValues: parseObject(row.current_values_json),
    proposedValues: parseObject(row.proposed_values_json),
    reason: row.reason,
    assignedTeacherId: row.assigned_teacher_id,
    escalationReason: row.escalation_reason,
    status: row.status,
    finalNote: row.final_note,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    approvals: approvals.map(item => ({
      stage: item.stage,
      decision: item.decision,
      reason: item.reason,
      createdAt: item.created_at,
      approverName: item.approver_name || '',
    })),
  };
}

function notification(
  env: Env,
  userId: string,
  type: string,
  title: string,
  body: string,
  relatedId: string,
  now: number
): D1PreparedStatement {
  return env.DB.prepare(
    'INSERT INTO user_notifications (id, user_id, type, title, body, encrypted_payload, related_id, created_at) VALUES (?, ?, ?, ?, ?, NULL, ?, ?)'
  ).bind(generateId('ntf'), userId, type, title, body, relatedId, now);
}

async function findCurrentClassGroup(
  env: Env,
  user: UserContext
): Promise<string | null> {
  const result = await env.DB.prepare(
    "SELECT gs.group_id FROM group_sections gs JOIN groups g ON g.id = gs.group_id WHERE gs.grade_id = ? AND UPPER(gs.section_id) = UPPER(?) AND UPPER(g.type) = 'CLASS' ORDER BY gs.group_id"
  ).bind(user.gradeId, user.sectionId).all<{ group_id: string }>();
  const groups = [...new Set((result.results || []).map(row => row.group_id))];
  if (groups.length === 1) return groups[0];
  const preferred = user.defaultGroupId?.trim();
  if (preferred && groups.includes(preferred)) return preferred;
  return null;
}

async function findAssignedTeacher(
  env: Env,
  groupId: string
): Promise<{ teacherId: string | null; escalationReason: string | null }> {
  const rows = await env.DB.prepare(
    "SELECT DISTINCT u.id AS teacher_id FROM teacher_assignments ta JOIN users u ON u.id = ta.teacher_id JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = u.id AND gm.status = 'ACTIVE' WHERE ta.group_id = ? AND UPPER(u.role) IN ('TEACHER', 'VERIFIED_TEACHER') AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE' ORDER BY u.id"
  ).bind(groupId).all<{ teacher_id: string }>();
  const ids = [...new Set((rows.results || []).map(row => row.teacher_id).filter(Boolean))];
  if (ids.length === 1) return { teacherId: ids[0], escalationReason: null };
  if (ids.length === 0) return { teacherId: null, escalationReason: 'NO_ACTIVE_ASSIGNED_TEACHER' };
  return { teacherId: null, escalationReason: 'AMBIGUOUS_ASSIGNED_TEACHER' };
}

function notifyActiveAdmins(
  env: Env,
  requestId: string,
  now: number,
  title: string,
  body: string
): D1PreparedStatement {
  return env.DB.prepare(
    "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) SELECT 'ntf_' || lower(hex(randomblob(16))), id, 'PROFILE_CHANGE_REVIEW', ?, ?, ?, ? FROM users WHERE UPPER(role) IN ('ADMIN', 'ADMINISTRATOR') AND COALESCE(status, 'ACTIVE') = 'ACTIVE' AND EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'PENDING_ADMIN')"
  ).bind(title, body, requestId, now, requestId);
}

export async function handleCreateProfileChangeRequest(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const role = normalizeRole(user.role);
  if (role !== Role.STUDENT && role !== Role.MODERATOR) {
    return errorResponse('PROFILE_REQUEST_ROLE_NOT_ALLOWED', 'هذا المسار مخصص للطالب ومشرف الشعبة.', 403);
  }

  let body: {
    fullName?: unknown;
    gradeId?: unknown;
    sectionId?: unknown;
    reason?: unknown;
    phoneNumber?: unknown;
  };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات الطلب غير صالحة.');
  }

  if (body.phoneNumber !== undefined) {
    return errorResponse('PHONE_CHANGE_NOT_SUPPORTED', 'تغيير رقم الهاتف يحتاج تحققاً مستقلاً من ملكية الرقم الجديد، وهذه الخدمة غير متاحة حالياً.', 422);
  }
  if (!boundedText(body.reason, 10, 500)) {
    return errorResponse('INVALID_REASON', 'اكتب سبباً واضحاً للطلب بين 10 و500 حرف.', 422);
  }

  const current = await env.DB.prepare(
    "SELECT id, full_name, grade_id, section_id, COALESCE(status, 'ACTIVE') AS status FROM users WHERE id = ? LIMIT 1"
  ).bind(user.userId).first<{
    id: string; full_name: string; grade_id: number; section_id: string; status: string;
  }>();
  if (!current || current.status !== 'ACTIVE') {
    return errorResponse('ACCOUNT_NOT_AVAILABLE', 'الحساب غير متاح حالياً.', 403);
  }

  const hasName = body.fullName !== undefined;
  const hasGrade = body.gradeId !== undefined;
  const hasSection = body.sectionId !== undefined;
  if (!hasName && !hasGrade && !hasSection) {
    return errorResponse('EMPTY_PROFILE_CHANGE', 'لم يتم تحديد أي بيانات للتعديل.', 422);
  }
  if (hasGrade !== hasSection) {
    return errorResponse('INCOMPLETE_ACADEMIC_TRANSFER', 'يجب تحديد الصف والشعبة معاً.', 422);
  }

  const currentValues: ProfileSnapshot = {
    fullName: current.full_name,
    gradeId: current.grade_id,
    sectionId: current.section_id,
  };
  const proposed: ProfileProposal = {};
  if (hasName) {
    if (!boundedText(body.fullName, 5, 160)) {
      return errorResponse('INVALID_NAME', 'الاسم المقترح غير صالح.', 422);
    }
    const name = body.fullName.trim().replace(/\s+/g, ' ');
    const validation = validateArabicFullName(name);
    if (!validation.isValid) return errorResponse('INVALID_NAME', validation.error || 'الاسم المقترح غير صالح.', 422);
    if (name !== current.full_name) proposed.fullName = name;
  }

  let groupId: string | null = null;
  let requestType: 'PERSONAL_PROFILE' | 'ACADEMIC_TRANSFER' = 'PERSONAL_PROFILE';
  let assignedTeacherId: string | null = null;
  let escalationReason: string | null = null;
  let status = 'PENDING_ADMIN';

  if (hasGrade && hasSection) {
    if (typeof body.gradeId !== 'number' || !Number.isInteger(body.gradeId) ||
        typeof body.sectionId !== 'string' || !isValidGradeSection(body.gradeId, body.sectionId)) {
      return errorResponse('INVALID_CLASS_ASSIGNMENT', 'الصف أو الشعبة المقترحة غير صالحة.', 422);
    }
    const section = body.sectionId.trim().toUpperCase();
    if (body.gradeId !== current.grade_id || section !== current.section_id.toUpperCase()) {
      proposed.gradeId = body.gradeId;
      proposed.sectionId = section;
      requestType = 'ACADEMIC_TRANSFER';
      groupId = await findCurrentClassGroup(env, user);
      if (groupId) {
        const assignment = await findAssignedTeacher(env, groupId);
        assignedTeacherId = assignment.teacherId;
        escalationReason = assignment.escalationReason;
      } else {
        escalationReason = 'CLASS_GROUP_NOT_FOUND';
      }
      status = assignedTeacherId ? 'PENDING_TEACHER' : 'PENDING_ADMIN';
    }
  }

  if (Object.keys(proposed).length === 0) {
    return errorResponse('NO_PROFILE_CHANGE', 'البيانات المقترحة مطابقة للبيانات الحالية.', 409);
  }

  const pending = await env.DB.prepare(
    "SELECT id FROM profile_change_requests WHERE requester_id = ? AND status IN ('PENDING_TEACHER', 'PENDING_ADMIN', 'APPLYING') LIMIT 1"
  ).bind(user.userId).first<{ id: string }>();
  if (pending) return errorResponse('PROFILE_REQUEST_ALREADY_PENDING', 'لديك طلب تعديل بيانات قيد المراجعة بالفعل.', 409);

  const now = Date.now();
  const requestId = generateId('pcr');
  const statements: D1PreparedStatement[] = [
    env.DB.prepare(
      'INSERT INTO profile_change_requests (id, requester_id, group_id, request_type, current_values_json, proposed_values_json, reason, assigned_teacher_id, escalation_reason, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
    ).bind(
      requestId, user.userId, groupId, requestType,
      JSON.stringify(currentValues), JSON.stringify(proposed), body.reason.trim(),
      assignedTeacherId, escalationReason, status, now, now
    ),
  ];

  if (status === 'PENDING_TEACHER' && assignedTeacherId) {
    statements.push(notification(
      env, assignedTeacherId, 'PROFILE_CHANGE_REVIEW',
      'طلب انتقال أكاديمي جديد',
      'يوجد طلب انتقال صف أو شعبة يحتاج مراجعتك الأولى.',
      requestId, now
    ));
  } else {
    statements.push(notifyActiveAdmins(
      env, requestId, now,
      requestType === 'ACADEMIC_TRANSFER' ? 'طلب انتقال أكاديمي يحتاج مراجعة المدير' : 'طلب تعديل بيانات جديد',
      'يوجد طلب تعديل بيانات ينتظر مراجعة إدارة المدرسة.'
    ));
  }

  try {
    const result = await env.DB.batch(statements);
    if (result[0]?.meta?.changes !== 1) return errorResponse('PROFILE_REQUEST_NOT_CREATED', 'لم يؤكد الخادم حفظ الطلب.', 503);
  } catch (error) {
    console.error('Failed to create profile change request:', error);
    return errorResponse('PROFILE_REQUEST_NOT_CREATED', 'تعذر حفظ الطلب حالياً. أعد المحاولة.', 503);
  }

  return jsonResponse({
    success: true,
    request: { id: requestId, requestType, status, escalationReason, createdAt: now },
    message: status === 'PENDING_TEACHER'
      ? 'تم إرسال الطلب إلى الأستاذ المكلّف للمراجعة الأولى.'
      : 'تم إرسال الطلب إلى إدارة المدرسة للمراجعة.',
  }, 201);
}

export async function handleGetMyProfileChangeRequests(
  user: UserContext,
  env: Env
): Promise<Response> {
  try {
    const rows = await env.DB.prepare(
      'SELECT * FROM profile_change_requests WHERE requester_id = ? ORDER BY created_at DESC LIMIT 50'
    ).bind(user.userId).all<ProfileRequestRow>();
    const requests = await Promise.all((rows.results || []).map(async row => {
      const approvals = await env.DB.prepare(
        'SELECT a.stage, a.decision, a.reason, a.created_at, u.full_name AS approver_name FROM profile_change_approvals a LEFT JOIN users u ON u.id = a.approver_id WHERE a.request_id = ? ORDER BY a.created_at'
      ).bind(row.id).all();
      return mapRequest(row, approvals.results || []);
    }));
    return jsonResponse({ success: true, requests });
  } catch (error) {
    console.error('Failed to load personal profile change requests:', error);
    return errorResponse('PROFILE_REQUESTS_UNAVAILABLE', 'تعذر تحميل طلبات تعديل البيانات حالياً.', 503);
  }
}

export async function handleGetProfileChangeInbox(
  user: UserContext,
  env: Env
): Promise<Response> {
  const role = normalizeRole(user.role);
  if (role !== Role.TEACHER && role !== Role.ADMIN) {
    return errorResponse('PROFILE_REQUEST_INBOX_FORBIDDEN', 'لا تملك صلاحية مراجعة طلبات تعديل البيانات.', 403);
  }
  const isTeacher = role === Role.TEACHER;
  const sql = isTeacher
    ? "SELECT r.*, u.full_name AS requester_name, u.phone_number AS requester_phone FROM profile_change_requests r JOIN users u ON u.id = r.requester_id WHERE r.assigned_teacher_id = ? AND r.status = 'PENDING_TEACHER' ORDER BY r.created_at ASC LIMIT 100"
    : "SELECT r.*, u.full_name AS requester_name, u.phone_number AS requester_phone FROM profile_change_requests r JOIN users u ON u.id = r.requester_id WHERE r.status = 'PENDING_ADMIN' ORDER BY r.created_at ASC LIMIT 100";
  try {
    const result = isTeacher
      ? await env.DB.prepare(sql).bind(user.userId).all<any>()
      : await env.DB.prepare(sql).all<any>();
    return jsonResponse({
      success: true,
      requests: (result.results || []).map(row => ({
        ...mapRequest(row),
        requesterName: row.requester_name,
        requesterPhone: row.requester_phone,
      })),
    });
  } catch (error) {
    console.error('Failed to load profile change inbox:', error);
    return errorResponse('PROFILE_REQUEST_INBOX_UNAVAILABLE', 'تعذر تحميل طلبات المراجعة حالياً.', 503);
  }
}

export async function handleDecideProfileChangeRequest(
  requestId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const role = normalizeRole(user.role);
  if (role !== Role.TEACHER && role !== Role.ADMIN) {
    return errorResponse('PROFILE_REQUEST_REVIEW_FORBIDDEN', 'لا تملك صلاحية مراجعة طلبات تعديل البيانات.', 403);
  }
  let body: { decision?: unknown; reason?: unknown };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات قرار المراجعة غير صالحة.');
  }
  const decision = typeof body.decision === 'string' ? body.decision.toUpperCase() : '';
  if (decision !== 'APPROVE' && decision !== 'REJECT') {
    return errorResponse('INVALID_REVIEW_DECISION', 'اختر اعتماد الطلب أو رفضه.', 422);
  }
  if (decision === 'REJECT' && !boundedText(body.reason, 5, 500)) {
    return errorResponse('REVIEW_REASON_REQUIRED', 'اكتب سبب الرفض بوضوح (5 إلى 500 حرف).', 422);
  }
  const reason = typeof body.reason === 'string' ? body.reason.trim().slice(0, 500) : '';
  if (!env.DB.batch) return errorResponse('ATOMIC_REVIEW_UNAVAILABLE', 'قاعدة البيانات لا تدعم تنفيذ قرار المراجعة بصورة ذرية.', 503);

  const row = await env.DB.prepare(
    'SELECT * FROM profile_change_requests WHERE id = ? LIMIT 1'
  ).bind(requestId).first<ProfileRequestRow>();
  if (!row) return errorResponse('PROFILE_REQUEST_NOT_FOUND', 'طلب تعديل البيانات غير موجود.', 404);
  if (row.requester_id === user.userId) {
    return errorResponse('SELF_APPROVAL_FORBIDDEN', 'لا يمكنك مراجعة طلب تعديل البيانات الخاص بك.', 403);
  }

  if (role === Role.TEACHER) {
    if (row.status !== 'PENDING_TEACHER' || row.assigned_teacher_id !== user.userId ||
        row.request_type !== 'ACADEMIC_TRANSFER' || !row.group_id) {
      return errorResponse('PROFILE_REQUEST_NOT_ASSIGNED', 'هذا الطلب ليس ضمن طلبات الشعبة المسندة إليك حالياً.', 403);
    }
    const nextStatus = decision === 'APPROVE' ? 'PENDING_ADMIN' : 'REJECTED';
    const now = Date.now();
    const statements = [
      env.DB.prepare(
        "UPDATE profile_change_requests SET status = ?, final_note = ?, updated_at = ?, resolved_at = ? WHERE id = ? AND status = 'PENDING_TEACHER' AND assigned_teacher_id = ? AND requester_id != ? AND EXISTS (SELECT 1 FROM teacher_assignments ta JOIN users t ON t.id = ta.teacher_id JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE' WHERE ta.teacher_id = ? AND ta.group_id = profile_change_requests.group_id AND UPPER(t.role) IN ('TEACHER', 'VERIFIED_TEACHER') AND COALESCE(t.status, 'ACTIVE') = 'ACTIVE')"
      ).bind(nextStatus, reason || null, now, decision === 'REJECT' ? now : null, requestId, user.userId, user.userId, user.userId),
      env.DB.prepare(
        "INSERT INTO profile_change_approvals (id, request_id, stage, approver_id, decision, reason, created_at) SELECT ?, ?, 'TEACHER', ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = ?)"
      ).bind(generateId('pca'), requestId, user.userId, decision === 'APPROVE' ? 'APPROVED' : 'REJECTED', reason || null, now, requestId, nextStatus),
    ];
    if (decision === 'APPROVE') {
      statements.push(notifyActiveAdmins(
        env, requestId, now,
        'طلب انتقال أكاديمي بعد مراجعة الأستاذ',
        'اعتمد الأستاذ المكلّف المراجعة الأولى، والطلب ينتظر قرار مدير المدرسة.'
      ));
    } else {
      statements.push(env.DB.prepare(
        "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) SELECT ?, ?, 'PROFILE_CHANGE_DECISION', 'تم رفض طلب تعديل البيانات', ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'REJECTED')"
      ).bind(generateId('ntf'), row.requester_id, reason, requestId, now, requestId));
    }
    const result = await env.DB.batch(statements);
    if (result[0]?.meta?.changes !== 1) {
      // The assigned teacher may lose the assignment while the request is waiting.
      // Escalate it instead of leaving it stranded in an inbox that no one can action.
      const escalationAt = Date.now();
      const escalation = await env.DB.batch([
        env.DB.prepare(
          "UPDATE profile_change_requests SET status = 'PENDING_ADMIN', assigned_teacher_id = NULL, escalation_reason = 'TEACHER_ASSIGNMENT_CHANGED', updated_at = ? WHERE id = ? AND status = 'PENDING_TEACHER' AND assigned_teacher_id = ? AND NOT EXISTS (SELECT 1 FROM teacher_assignments ta JOIN users t ON t.id = ta.teacher_id JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE' WHERE ta.teacher_id = ? AND ta.group_id = profile_change_requests.group_id AND UPPER(t.role) IN ('TEACHER', 'VERIFIED_TEACHER') AND COALESCE(t.status, 'ACTIVE') = 'ACTIVE')"
        ).bind(escalationAt, requestId, user.userId, user.userId),
        notifyActiveAdmins(
          env,
          requestId,
          escalationAt,
          'تعذّر إكمال مراجعة النقل؛ أُحيل الطلب إلى المدير',
          'تغيّر إسناد الأستاذ أثناء انتظار المراجعة، لذا أُحيل الطلب إلى إدارة المدرسة.'
        ),
        env.DB.prepare(
          "INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) SELECT ?, 'ESCALATE_PROFILE_CHANGE_REQUEST', ?, 'TEACHER', ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'PENDING_ADMIN' AND escalation_reason = 'TEACHER_ASSIGNMENT_CHANGED' AND updated_at = ?)"
        ).bind(
          generateId('audit'),
          user.userId,
          row.requester_id,
          JSON.stringify({ requestId, reason: 'TEACHER_ASSIGNMENT_CHANGED' }),
          escalationAt,
          requestId,
          escalationAt
        ),
      ]);

      if (escalation[0]?.meta?.changes === 1) {
        return jsonResponse({
          success: true,
          status: 'PENDING_ADMIN',
          escalationReason: 'TEACHER_ASSIGNMENT_CHANGED',
          message: 'تغيّر إسناد الأستاذ المكلّف بالمراجعة، وأُحيل الطلب تلقائياً إلى المدير.',
        });
      }
      return errorResponse('PROFILE_REQUEST_ALREADY_REVIEWED', 'تمت مراجعة الطلب أو تغيّرت حالته بالفعل.', 409);
    }
    return jsonResponse({
      success: true,
      status: nextStatus,
      message: decision === 'APPROVE' ? 'تم اعتماد المراجعة الأولى وإحالة الطلب إلى المدير.' : 'تم رفض الطلب وإشعار صاحبه.',
    });
  }

  if (role !== Role.ADMIN || row.status !== 'PENDING_ADMIN') {
    return errorResponse('PROFILE_REQUEST_NOT_PENDING_ADMIN', 'هذا الطلب ليس بانتظار قرار مدير المدرسة.', 409);
  }

  const now = Date.now();
  if (decision === 'REJECT') {
    const result = await env.DB.batch([
      env.DB.prepare(
        "UPDATE profile_change_requests SET status = 'REJECTED', final_note = ?, updated_at = ?, resolved_at = ? WHERE id = ? AND status = 'PENDING_ADMIN' AND requester_id != ?"
      ).bind(reason, now, now, requestId, user.userId),
      env.DB.prepare(
        "INSERT INTO profile_change_approvals (id, request_id, stage, approver_id, decision, reason, created_at) SELECT ?, ?, 'ADMIN', ?, 'REJECTED', ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'REJECTED')"
      ).bind(generateId('pca'), requestId, user.userId, reason, now, requestId),
      env.DB.prepare(
        "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) SELECT ?, ?, 'PROFILE_CHANGE_DECISION', 'تم رفض طلب تعديل البيانات', ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'REJECTED')"
      ).bind(generateId('ntf'), row.requester_id, reason, requestId, now, requestId),
      env.DB.prepare(
        "INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) SELECT ?, 'REJECT_PROFILE_CHANGE_REQUEST', ?, 'ADMIN', ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'REJECTED')"
      ).bind(generateId('audit'), user.userId, row.requester_id, JSON.stringify({ requestId, requestType: row.request_type }), now, requestId),
    ]);
    if (result[0]?.meta?.changes !== 1) return errorResponse('PROFILE_REQUEST_ALREADY_REVIEWED', 'تمت مراجعة هذا الطلب بالفعل.', 409);
    return jsonResponse({ success: true, status: 'REJECTED', message: 'تم رفض الطلب وإشعار صاحبه.' });
  }

  const current = parseObject(row.current_values_json) as unknown as ProfileSnapshot;
  const proposed = parseObject(row.proposed_values_json) as unknown as ProfileProposal;
  const nextName = proposed.fullName || current.fullName;
  const nextGradeId = proposed.gradeId ?? current.gradeId;
  const nextSectionId = (proposed.sectionId || current.sectionId).toUpperCase();
  if (proposed.gradeId !== undefined && !isValidGradeSection(nextGradeId, nextSectionId)) {
    return errorResponse('INVALID_CLASS_ASSIGNMENT', 'الصف أو الشعبة المقترحة لم تعد صالحة.', 409);
  }

  let targetGroupId = '';
  let targetGroupName = '';
  if (row.request_type === 'ACADEMIC_TRANSFER') {
    const year = await env.DB.prepare(
      'SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1'
    ).first<{ id: string }>();
    if (!year?.id) return errorResponse('ACADEMIC_YEAR_UNAVAILABLE', 'لا توجد سنة دراسية نشطة.', 503);
    targetGroupId = 'class_' + nextGradeId + '_' + nextSectionId;
    const gradeNames: Record<number, string> = {
      7: 'الصف السابع', 8: 'الصف الثامن', 9: 'الصف التاسع',
      10: 'الأول الثانوي', 11: 'الثاني الثانوي', 12: 'الثالث الثانوي',
    };
    targetGroupName = (gradeNames[nextGradeId] || 'الصف ' + nextGradeId) + ' — شعبة (' + nextSectionId + ')';
  }

  const statements: D1PreparedStatement[] = [
    env.DB.prepare(
      "UPDATE users SET full_name = ?, grade_id = ?, section_id = ?, updated_at = ? WHERE id = ? AND full_name = ? AND grade_id = ? AND UPPER(section_id) = UPPER(?) AND EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'PENDING_ADMIN' AND requester_id != ?)"
    ).bind(nextName, nextGradeId, nextSectionId, now, row.requester_id, current.fullName, current.gradeId, current.sectionId, requestId, user.userId),
    env.DB.prepare(
      "UPDATE profile_change_requests SET status = 'APPLIED', final_note = ?, updated_at = ?, resolved_at = ? WHERE id = ? AND status = 'PENDING_ADMIN' AND changes() = 1"
    ).bind(reason || null, now, now, requestId),
    env.DB.prepare(
      "INSERT OR IGNORE INTO groups (id, name, type, description, academic_year_id, created_at) SELECT ?, ?, 'CLASS', ?, (SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1), ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED') AND ? != ''"
    ).bind(targetGroupId, targetGroupName, targetGroupName, now, requestId, targetGroupId),
    env.DB.prepare(
      "INSERT OR IGNORE INTO group_sections (group_id, grade_id, section_id) SELECT ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED') AND ? != ''"
    ).bind(targetGroupId, nextGradeId, nextSectionId, requestId, targetGroupId),
    env.DB.prepare(
      "DELETE FROM group_members WHERE user_id = ? AND (group_id = ? OR group_id IN (SELECT id FROM groups WHERE UPPER(type) = 'CLASS' AND id != ?)) AND EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED') AND ? != ''"
    ).bind(row.requester_id, row.group_id, targetGroupId, requestId, targetGroupId),
    env.DB.prepare(
      "INSERT INTO group_members (group_id, user_id, role, status, joined_at) SELECT ?, u.id, CASE WHEN UPPER(u.role) = 'MODERATOR' THEN 'MODERATOR' ELSE 'STUDENT' END, 'ACTIVE', ? FROM users u WHERE u.id = ? AND EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED') AND ? != '' ON CONFLICT DO UPDATE SET role = excluded.role, status = 'ACTIVE', joined_at = excluded.joined_at"
    ).bind(targetGroupId, now, row.requester_id, requestId, targetGroupId),
    env.DB.prepare(
      "INSERT INTO profile_change_approvals (id, request_id, stage, approver_id, decision, reason, created_at) SELECT ?, ?, 'ADMIN', ?, 'APPROVED', ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED')"
    ).bind(generateId('pca'), requestId, user.userId, reason || null, now, requestId),
    env.DB.prepare(
      "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) SELECT ?, ?, 'PROFILE_CHANGE_DECISION', 'تم اعتماد طلب تعديل البيانات', 'وافقت إدارة المدرسة وتم تطبيق التعديل.', ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED')"
    ).bind(generateId('ntf'), row.requester_id, requestId, now, requestId),
    env.DB.prepare(
      "INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) SELECT ?, 'APPLY_PROFILE_CHANGE_REQUEST', ?, 'ADMIN', ?, ?, ? WHERE EXISTS (SELECT 1 FROM profile_change_requests WHERE id = ? AND status = 'APPLIED')"
    ).bind(generateId('audit'), user.userId, row.requester_id, JSON.stringify({ requestId, requestType: row.request_type, gradeId: nextGradeId, sectionId: nextSectionId }), now, requestId),
  ];

  const result = await env.DB.batch(statements);
  if (result[0]?.meta?.changes !== 1 || result[1]?.meta?.changes !== 1) {
    return errorResponse('PROFILE_SNAPSHOT_CHANGED', 'تغيرت بيانات الحساب قبل التطبيق؛ لم يُنفذ الطلب. أرسل طلباً جديداً بالقيم الحالية.', 409);
  }
  return jsonResponse({ success: true, status: 'APPLIED', message: 'تم اعتماد الطلب وتحديث البيانات والعضوية الأكاديمية.' });
}
