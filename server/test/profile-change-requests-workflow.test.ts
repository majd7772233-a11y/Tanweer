import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  handleCreateProfileChangeRequest,
  handleDecideProfileChangeRequest,
} from '../src/services/profileRequests';

type AnyRow = Record<string, any>;

class FakeStatement {
  values: unknown[] = [];
  constructor(readonly db: FakeProfileDb, readonly sql: string) {}
  bind(...values: unknown[]) { this.values = values; return this; }
  async first<T>() { return this.db.first(this.sql, this.values) as T | null; }
  async all<T>() { return { results: this.db.all(this.sql, this.values) as T[] }; }
  async run() { return this.db.run(this.sql, this.values); }
}

class FakeProfileDb {
  user: AnyRow = {
    id: 'student_1',
    full_name: 'محمد علي حسن',
    grade_id: 9,
    section_id: 'A',
    status: 'ACTIVE',
    role: 'STUDENT',
  };
  groupIds = ['class_9_A'];
  teacherIds = ['teacher_1'];
  adminIds = ['admin_1'];
  teacherAssignmentActive = true;
  academicYearId = 'year_2026';
  requests: AnyRow[] = [];
  approvals: AnyRow[] = [];
  notifications: AnyRow[] = [];
  memberships: AnyRow[] = [{ group_id: 'class_9_A', user_id: 'student_1', role: 'STUDENT', status: 'ACTIVE' }];
  groups: AnyRow[] = [];
  lastChanges = 0;

  prepare(sql: string) { return new FakeStatement(this, sql); }

  async batch(statements: FakeStatement[]) {
    const results = [];
    for (const statement of statements) results.push(await statement.run());
    return results;
  }

  first(sql: string, values: unknown[]): AnyRow | null {
    if (sql.includes('FROM users WHERE id = ?') && sql.includes('full_name')) {
      return values[0] === this.user.id ? { ...this.user } : null;
    }
    if (sql.includes('FROM profile_change_requests') && sql.includes('requester_id = ?') && sql.includes("status IN")) {
      const found = this.requests.find(row =>
        row.requester_id === values[0] &&
        ['PENDING_TEACHER', 'PENDING_ADMIN', 'APPLYING'].includes(row.status)
      );
      return found ? { id: found.id } : null;
    }
    if (sql.includes('FROM profile_change_requests WHERE id = ?')) {
      const row = this.requests.find(item => item.id === values[0]);
      return row ? { ...row } : null;
    }
    if (sql.includes('FROM academic_years')) return this.academicYearId ? { id: this.academicYearId } : null;
    return null;
  }

  all(sql: string, values: unknown[]): AnyRow[] {
    if (sql.includes('FROM group_sections gs JOIN groups')) {
      return this.groupIds.map(group_id => ({ group_id }));
    }
    if (sql.includes('FROM teacher_assignments ta JOIN users')) {
      return this.teacherIds.map(teacher_id => ({ teacher_id }));
    }
    if (sql.includes('FROM users WHERE UPPER(role) IN') && sql.includes("status, 'ACTIVE'")) {
      return this.adminIds.map(id => ({ id }));
    }
    return [];
  }

  async run(sql: string, values: unknown[]) {
    let changes = 0;

    if (sql.startsWith('INSERT INTO profile_change_requests')) {
      const [id, requester_id, group_id, request_type, current_values_json,
        proposed_values_json, reason, assigned_teacher_id, escalation_reason,
        status, created_at, updated_at] = values as any[];
      this.requests.push({
        id, requester_id, group_id, request_type, current_values_json,
        proposed_values_json, reason, assigned_teacher_id, escalation_reason,
        status, created_at, updated_at, final_note: null, resolved_at: null,
      });
      changes = 1;
    } else if (sql.startsWith('INSERT INTO user_notifications')) {
      if (sql.includes("SELECT 'ntf_' || lower(hex(randomblob(16))), id") && sql.includes('FROM users')) {
        const [title, body, related_id, created_at] = values as any[];
        const request = this.requests.find(item => item.id === related_id && item.status === 'PENDING_ADMIN');
        if (request) {
          for (const adminId of this.adminIds) {
            this.notifications.push({
              id: 'ntf_test_' + (this.notifications.length + 1),
              user_id: adminId,
              type: 'PROFILE_CHANGE_REVIEW',
              title,
              body,
              related_id,
              created_at,
            });
            changes++;
          }
        }      } else {
        const [id, user_id, type, title, body, related_id, created_at] = values as any[];
        this.notifications.push({ id, user_id, type, title, body, related_id, created_at });
        changes = 1;
      }
    } else if (sql.startsWith('UPDATE profile_change_requests') && sql.includes("assigned_teacher_id = NULL") && sql.includes("TEACHER_ASSIGNMENT_CHANGED")) {
      const [updatedAt, requestId, teacherId, checkedTeacherId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (row && row.status === 'PENDING_TEACHER' &&
          row.assigned_teacher_id === teacherId &&
          teacherId === checkedTeacherId &&
          !this.teacherAssignmentActive) {
        row.status = 'PENDING_ADMIN';
        row.assigned_teacher_id = null;
        row.escalation_reason = 'TEACHER_ASSIGNMENT_CHANGED';
        row.updated_at = updatedAt;
        changes = 1;
      }
    } else if (sql.startsWith('UPDATE profile_change_requests') && sql.includes("status = ?")) {
      const [nextStatus, finalNote, updatedAt, resolvedAt, requestId, teacherId, requesterId, activeTeacherId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (row && row.status === 'PENDING_TEACHER' && row.assigned_teacher_id === teacherId &&
          row.requester_id !== requesterId && activeTeacherId === teacherId && this.teacherAssignmentActive) {
        row.status = nextStatus;
        row.final_note = finalNote;
        row.updated_at = updatedAt;
        row.resolved_at = resolvedAt;
        changes = 1;
      }
    } else if (sql.startsWith('UPDATE profile_change_requests') && sql.includes("status = 'REJECTED'")) {
      const [reason, updatedAt, resolvedAt, requestId, actorId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (row && row.status === 'PENDING_ADMIN' && row.requester_id !== actorId) {
        row.status = 'REJECTED';
        row.final_note = reason;
        row.updated_at = updatedAt;
        row.resolved_at = resolvedAt;
        changes = 1;
      }
    } else if (sql.startsWith('UPDATE users SET full_name')) {
      const [fullName, gradeId, sectionId, updatedAt, userId, oldName, oldGrade, oldSection, requestId, actorId] = values as any[];
      const request = this.requests.find(item => item.id === requestId);
      if (request && request.status === 'PENDING_ADMIN' && request.requester_id === userId &&
          request.requester_id !== actorId &&
          this.user.id === userId && this.user.full_name === oldName &&
          this.user.grade_id === oldGrade && this.user.section_id.toUpperCase() === String(oldSection).toUpperCase()) {
        this.user.full_name = fullName;
        this.user.grade_id = gradeId;
        this.user.section_id = sectionId;
        this.user.updated_at = updatedAt;
        changes = 1;
      }
    } else if (sql.startsWith("UPDATE profile_change_requests SET status = 'APPLIED'")) {
      const previousChanges = this.lastChanges;
      const [finalNote, updatedAt, resolvedAt, requestId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (previousChanges === 1 && row && row.status === 'PENDING_ADMIN') {
        row.status = 'APPLIED';
        row.final_note = finalNote;
        row.updated_at = updatedAt;
        row.resolved_at = resolvedAt;
        changes = 1;
      }
    } else if (sql.startsWith('INSERT INTO profile_change_approvals')) {
      const isTeacherStage = sql.includes("'TEACHER'");
      const stage = isTeacherStage ? 'TEACHER' : 'ADMIN';
      const id = values[0] as string;
      const requestId = values[1] as string;
      const approverId = values[2] as string;
      const decision = isTeacherStage ? String(values[3]) : (sql.includes("'APPROVED'") ? 'APPROVED' : 'REJECTED');
      const reason = isTeacherStage ? values[4] : values[3];
      const createdAt = isTeacherStage ? values[5] : values[4];
      const nextStatus = stage === 'TEACHER'
        ? (decision === 'APPROVED' ? 'PENDING_ADMIN' : 'REJECTED')
        : (decision === 'APPROVED' ? 'APPLIED' : 'REJECTED');
      const row = this.requests.find(item => item.id === requestId);
      if (row && row.status === nextStatus && row.requester_id !== approverId &&
          !this.approvals.some(item => item.request_id === requestId && item.stage === stage)) {
        this.approvals.push({ id, request_id: requestId, stage, approver_id: approverId, decision, reason, created_at: createdAt });
        changes = 1;
      }
    } else if (sql.startsWith('INSERT OR IGNORE INTO groups')) {
      const [id, name] = values;
      if (!this.groups.some(item => item.id === id)) this.groups.push({ id, name });
      changes = 1;
    } else if (sql.startsWith('DELETE FROM group_members')) {
      const [userId, oldGroupId, targetGroupId, requestId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (row?.status === 'APPLIED') {
        const oldLength = this.memberships.length;
        this.memberships = this.memberships.filter(item =>
          item.user_id !== userId ||
          (item.group_id !== oldGroupId && !(item.group_id.startsWith('class_') && item.group_id !== targetGroupId))
        );
        changes = oldLength - this.memberships.length;
      }
    } else if (sql.startsWith('INSERT INTO group_members')) {
      const [groupId, now, userId, requestId] = values as any[];
      const row = this.requests.find(item => item.id === requestId);
      if (row?.status === 'APPLIED') {
        const existing = this.memberships.find(item => item.group_id === groupId && item.user_id === userId);
        if (existing) {
          existing.role = 'STUDENT';
          existing.status = 'ACTIVE';
          existing.joined_at = now;
        } else {
          this.memberships.push({ group_id: groupId, user_id: userId, role: 'STUDENT', status: 'ACTIVE', joined_at: now });
        }
        changes = 1;
      }    } else if (sql.startsWith('INSERT INTO role_audit_log')) {
      changes = 1;
    } else if (sql.startsWith('INSERT OR IGNORE INTO group_sections')) {
      changes = 1;
    }

    this.lastChanges = changes;
    return { meta: { changes } };
  }
}

function makeUser(role: string, userId = 'student_1'): UserContext {
  return {
    userId,
    phoneNumber: '777000000',
    fullName: userId === 'student_1' ? 'محمد علي حسن' : 'اسم مستخدم تجريبي',
    gradeId: 9,
    sectionId: 'A',
    role,
    defaultGroupId: 'class_9_A',
  };
}

function makeRequest(body: Record<string, unknown>) {
  return new Request('https://tanweer.test/api/v1/profile-change-requests', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
}

function decisionRequest(decision: string, reason = 'سبب قرار واضح ومحدد') {
  return new Request('https://tanweer.test/api/v1/profile-change-requests/pcr_1/decision', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ decision, reason }),
  });
}

function basePendingRequest(db: FakeProfileDb, status = 'PENDING_TEACHER') {
  db.requests.push({
    id: 'pcr_1',
    requester_id: 'student_1',
    group_id: 'class_9_A',
    request_type: 'ACADEMIC_TRANSFER',
    current_values_json: JSON.stringify({ fullName: 'محمد علي حسن', gradeId: 9, sectionId: 'A' }),
    proposed_values_json: JSON.stringify({ gradeId: 10, sectionId: 'B' }),
    reason: 'سبب انتقال أكاديمي واضح',
    assigned_teacher_id: 'teacher_1',
    escalation_reason: null,
    status,
    created_at: 1,
    updated_at: 1,
  });
}

describe('Profile change approval workflow', () => {
  it('routes transfers to the unique active assigned teacher first', async () => {
    const db = new FakeProfileDb();
    const response = await handleCreateProfileChangeRequest(
      makeUser('STUDENT'),
      makeRequest({ gradeId: 10, sectionId: 'B', reason: 'انتقال إلى شعبة أخرى لأسباب تعليمية' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    expect(db.requests[0].status).toBe('PENDING_TEACHER');
    expect(db.requests[0].assigned_teacher_id).toBe('teacher_1');
    expect(db.notifications[0].user_id).toBe('teacher_1');
  });

  it('escalates when there is no active assigned teacher', async () => {
    const db = new FakeProfileDb();
    db.teacherIds = [];
    const response = await handleCreateProfileChangeRequest(
      makeUser('STUDENT'),
      makeRequest({ gradeId: 10, sectionId: 'B', reason: 'انتقال إلى شعبة أخرى لأسباب تعليمية' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
    expect(db.requests[0].escalation_reason).toBe('NO_ACTIVE_ASSIGNED_TEACHER');
    expect(db.notifications[0].user_id).toBe('admin_1');
  });

  it('creates a distinct notification for each active administrator', async () => {
    const db = new FakeProfileDb();
    db.teacherIds = [];
    db.adminIds = ['admin_1', 'admin_2', 'admin_3'];
    const response = await handleCreateProfileChangeRequest(
      makeUser('STUDENT'),
      makeRequest({ gradeId: 10, sectionId: 'B', reason: 'انتقال إلى شعبة أخرى لأسباب تعليمية' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    const notifications = db.notifications.filter(item => item.type === 'PROFILE_CHANGE_REVIEW');
    expect(notifications).toHaveLength(3);
    expect(new Set(notifications.map(item => item.id)).size).toBe(3);
    expect(new Set(notifications.map(item => item.user_id))).toEqual(new Set(db.adminIds));
  });
  it('escalates instead of choosing an arbitrary teacher when assignments are ambiguous', async () => {
    const db = new FakeProfileDb();
    db.teacherIds = ['teacher_1', 'teacher_2'];
    const response = await handleCreateProfileChangeRequest(
      makeUser('MODERATOR'),
      makeRequest({ gradeId: 10, sectionId: 'B', reason: 'انتقال إلى شعبة أخرى لأسباب تعليمية' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
    expect(db.requests[0].escalation_reason).toBe('AMBIGUOUS_ASSIGNED_TEACHER');
  });

  it('routes personal name changes from students to the admin inbox', async () => {
    const db = new FakeProfileDb();
    const response = await handleCreateProfileChangeRequest(
      makeUser('STUDENT'),
      makeRequest({ fullName: 'محمد عبدالله علي', reason: 'تصحيح كتابة الاسم في السجل المدرسي' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    expect(db.requests[0].request_type).toBe('PERSONAL_PROFILE');
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
    expect(db.requests[0].assigned_teacher_id).toBeNull();
  });

  it('does not allow a teacher or admin to create student profile requests', async () => {
    const db = new FakeProfileDb();
    for (const role of ['TEACHER', 'ADMIN']) {
      const response = await handleCreateProfileChangeRequest(
        makeUser(role),
        makeRequest({ fullName: 'محمد عبدالله علي', reason: 'تصحيح كتابة الاسم في السجل المدرسي' }),
        { DB: db } as unknown as Env
      );
      expect(response.status).toBe(403);
    }
    expect(db.requests).toHaveLength(0);
  });

  it('forbids self-approval for an administrator', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db, 'PENDING_ADMIN');
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('ADMIN', 'student_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
    expect(db.user.grade_id).toBe(9);
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
  });

  it('prevents an unassigned teacher from reviewing a transfer', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db);
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('TEACHER', 'teacher_2'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
    expect(db.requests[0].status).toBe('PENDING_TEACHER');
  });

  it('requires teacher approval before the administrator can make the final decision', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db);
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('ADMIN', 'admin_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(409);
    expect(db.user.grade_id).toBe(9);
    expect(db.requests[0].status).toBe('PENDING_TEACHER');
  });

  it('escalates a pending transfer when the assigned teacher loses the class assignment', async () => {
    const db = new FakeProfileDb();
    db.teacherAssignmentActive = false;
    basePendingRequest(db);
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('TEACHER', 'teacher_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.status).toBe('PENDING_ADMIN');
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
    expect(db.requests[0].assigned_teacher_id).toBeNull();
    expect(db.requests[0].escalation_reason).toBe('TEACHER_ASSIGNMENT_CHANGED');
    expect(db.user.grade_id).toBe(9);
    expect(db.notifications.some(item => item.user_id === 'admin_1')).toBe(true);
  });

  it('moves an approved transfer from teacher review to the admin stage', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db);
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('TEACHER', 'teacher_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    expect(db.requests[0].status).toBe('PENDING_ADMIN');
    expect(db.approvals).toHaveLength(1);
    expect(db.approvals[0].stage).toBe('TEACHER');
    expect(db.user.grade_id).toBe(9);
    expect(db.notifications.some(item => item.user_id === 'admin_1')).toBe(true);
  });

  it('rejecting a request leaves the original class and membership unchanged', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db, 'PENDING_ADMIN');
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('ADMIN', 'admin_1'),
      decisionRequest('REJECT', 'لا توجد مبررات كافية للنقل'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    expect(db.requests[0].status).toBe('REJECTED');
    expect(db.user.grade_id).toBe(9);
    expect(db.memberships).toHaveLength(1);
    expect(db.approvals[0].decision).toBe('REJECTED');
  });

  it('reactivates a pre-existing inactive membership in the approved target class', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db, 'PENDING_ADMIN');
    db.memberships.push({
      group_id: 'class_10_B',
      user_id: 'student_1',
      role: 'STUDENT',
      status: 'PENDING',
      joined_at: 2,
    });
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('ADMIN', 'admin_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    const targetMembership = db.memberships.find(item =>
      item.group_id === 'class_10_B' && item.user_id === 'student_1'
    );
    expect(targetMembership?.status).toBe('ACTIVE');
    expect(targetMembership?.role).toBe('STUDENT');
  });
  it('admin approval atomically updates profile and class membership after teacher stage', async () => {
    const db = new FakeProfileDb();
    basePendingRequest(db, 'PENDING_ADMIN');
    const response = await handleDecideProfileChangeRequest(
      'pcr_1',
      makeUser('ADMIN', 'admin_1'),
      decisionRequest('APPROVE'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    expect(db.requests[0].status).toBe('APPLIED');
    expect(db.user.grade_id).toBe(10);
    expect(db.user.section_id).toBe('B');
    expect(db.memberships.some(item => item.group_id === 'class_10_B' && item.user_id === 'student_1')).toBe(true);
    expect(db.approvals[0].stage).toBe('ADMIN');
    expect(db.notifications.some(item => item.user_id === 'student_1')).toBe(true);
  });
});
