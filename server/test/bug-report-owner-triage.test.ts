import { describe, expect, it } from 'vitest';
import { Env } from '../src/env';
import { handleGetOwnerBugReports, handleUpdateOwnerBugReport } from '../src/services/bugReports';

class Statement {
  values: unknown[] = [];
  constructor(readonly db: FakeTriageDb, readonly sql: string) {}
  bind(...values: unknown[]) { this.values = values; return this; }
  async first<T>() { return this.db.first(this.sql, this.values) as T | null; }
  async all<T>() { return { results: this.db.all(this.sql) as T[] }; }
  async run() { return this.db.run(this.sql, this.values); }
}

class FakeTriageDb {
  report: any = {
    id: 'bug_1',
    reporter_id: 'student_1',
    status: 'NEW',
    severity: 'NORMAL',
    owner_notes: null,
    assigned_to: null,
    updated_at: 10,
  };
  assignees = new Set(['teacher_1', 'admin_1', 'verified_teacher_1']);
  notifications: any[] = [];
  audit: any[] = [];
  updates = 0;
  staleReadVersion: number | null = null;

  all(sql: string) {
    if (sql.includes('SELECT id, full_name, UPPER(role) AS role FROM users')) {
      return [
        { id: 'teacher_1', full_name: 'Teacher One', role: 'TEACHER' },
        { id: 'verified_teacher_1', full_name: 'Verified Teacher', role: 'VERIFIED_TEACHER' },
        { id: 'admin_1', full_name: 'Admin One', role: 'ADMIN' },
      ];
    }
    return [];
  }
  prepare(sql: string) { return new Statement(this, sql); }

  async batch(statements: Statement[]) {
    const results = [];
    for (const statement of statements) results.push(await statement.run());
    return results;
  }

  first(sql: string, values: unknown[]) {
    if (sql.includes('FROM bug_reports WHERE id = ?')) {
      return values[0] === this.report.id
        ? { ...this.report, updated_at: this.staleReadVersion ?? this.report.updated_at }
        : null;
    }
    if (sql.includes('FROM users WHERE id = ?')) {
      return this.assignees.has(String(values[0])) ? { id: values[0] } : null;
    }
    return null;
  }

  async run(sql: string, values: unknown[]) {
    if (sql.startsWith('UPDATE bug_reports SET status')) {
      const [status, severity, notes, assignedTo, updatedAt, resolvedAt, id, expectedUpdatedAt] = values as any[];
      if (id !== this.report.id || expectedUpdatedAt !== this.report.updated_at) {
        return { meta: { changes: 0 } };
      }
      Object.assign(this.report, {
        status, severity, owner_notes: notes, assigned_to: assignedTo,
        updated_at: updatedAt, resolved_at: resolvedAt,
      });
      this.updates++;
      return { meta: { changes: 1 } };
    }
    if (sql.startsWith('INSERT INTO role_audit_log')) {
      this.audit.push(values);
      return { meta: { changes: 1 } };
    }
    if (sql.startsWith('INSERT INTO user_notifications')) {
      const [id, userId, body, relatedId, createdAt, reportId, updatedAt] = values as any[];
      if (this.report.id === reportId && this.report.updated_at === updatedAt) {
        this.notifications.push({ id, userId, body, relatedId, createdAt });
        return { meta: { changes: 1 } };
      }
      return { meta: { changes: 0 } };
    }
    return { meta: { changes: 0 } };
  }
}

function review(body: Record<string, unknown>) {
  return new Request('https://tanweer.test/api/dashboard/bug-reports/bug_1/status', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
}

describe('Owner bug-report triage', () => {
  it('updates status, severity, assignment and private notes and notifies the reporter of the status change', async () => {
    const db = new FakeTriageDb();
    const response = await handleUpdateOwnerBugReport(
      'bug_1',
      'owner_1',
      review({
        status: 'INVESTIGATING',
        severity: 'HIGH',
        ownerNotes: '???? ?????? ?? ????? ??????? ??? Android 14.',
        assignedTo: 'teacher_1',
      }),
      { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.success).toBe(true);
    expect(db.report.status).toBe('INVESTIGATING');
    expect(db.report.severity).toBe('HIGH');
    expect(db.report.assigned_to).toBe('teacher_1');
    expect(db.report.owner_notes).toContain('Android 14');
    expect(db.audit).toHaveLength(1);
    expect(db.notifications).toHaveLength(1);
    expect(db.notifications[0].userId).toBe('student_1');
    expect(db.notifications[0].body).not.toContain('Android 14');
  });

  it('does not notify the reporter when only internal notes and assignment change', async () => {
    const db = new FakeTriageDb();
    const response = await handleUpdateOwnerBugReport(
      'bug_1',
      'owner_1',
      review({ ownerNotes: '?????? ?????? ???', assignedTo: 'teacher_1' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    expect(db.report.owner_notes).toBe('?????? ?????? ???');
    expect(db.notifications).toHaveLength(0);
    expect(db.audit).toHaveLength(1);
  });

  it('returns only the active eligible roles as owner report assignees', async () => {
    const db = new FakeTriageDb();
    const response = await handleGetOwnerBugReports(
      new Request('https://tanweer.test/api/dashboard/bug-reports'),
      { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.assignees.map((person: any) => person.role)).toEqual([
      'TEACHER', 'VERIFIED_TEACHER', 'ADMIN',
    ]);
    expect(body.assignees.some((person: any) => person.role === 'STUDENT')).toBe(false);
  });

  it('allows an active verified teacher to be assigned to a report', async () => {
    const db = new FakeTriageDb();
    const response = await handleUpdateOwnerBugReport(
      'bug_1',
      'owner_1',
      review({ assignedTo: 'verified_teacher_1' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(200);
    expect(db.report.assigned_to).toBe('verified_teacher_1');
  });
  it('rejects invalid status, severity, and inactive assignee values', async () => {
    const cases = [
      { status: 'PENDING_ADMIN' },
      { severity: 'URGENT' },
      { assignedTo: 'disabled_user' },
    ];
    for (const body of cases) {
      const db = new FakeTriageDb();
      const response = await handleUpdateOwnerBugReport(
        'bug_1',
        'owner_1',
        review(body),
        { DB: db } as unknown as Env
      );
      expect(response.status).toBe(422);
      expect(db.updates).toBe(0);
    }
  });

  it('uses optimistic updated_at protection when another owner action wins the race', async () => {
    const db = new FakeTriageDb();
    db.report.updated_at = 11;
    db.staleReadVersion = 10;
    const response = await handleUpdateOwnerBugReport(
      'bug_1',
      'owner_1',
      review({ status: 'TRIAGED' }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(409);
    expect(db.report.status).toBe('NEW');
    expect(db.updates).toBe(0);
  });
});
