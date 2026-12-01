import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  handleCreateBugReport,
  handleGetMyBugReports,
} from '../src/services/bugReports';

type Row = Record<string, any>;

class FakeStatement {
  values: unknown[] = [];
  constructor(readonly db: FakeBugDb, readonly sql: string) {}
  bind(...values: unknown[]) { this.values = values; return this; }
  async first<T>() { return this.db.first(this.sql, this.values) as T | null; }
  async all<T>() { return { results: this.db.all(this.sql, this.values) as T[] }; }
  async run() { return this.db.run(this.sql, this.values); }
}

class FakeBugDb {
  reports: Row[] = [];
  attachments: Row[] = [];
  media: Row[] = [];
  calls = 0;
  rateCount = 0;

  prepare(sql: string) { return new FakeStatement(this, sql); }

  async batch(statements: FakeStatement[]) {
    const result = [];
    for (const statement of statements) result.push(await statement.run());
    return result;
  }

  first(sql: string, values: unknown[]): Row | null {
    if (sql.includes('FROM bug_reports') && sql.includes('client_request_id')) {
      const row = this.reports.find(item =>
        item.reporter_id === values[0] && item.client_request_id === values[1]
      );
      return row ? { id: row.id, status: row.status, created_at: row.created_at } : null;
    }
    if (sql.includes('COUNT(*) AS total FROM bug_reports')) return { total: this.rateCount };
    if (sql.includes('FROM media_blobs WHERE id = ?')) {
      const media = this.media.find(item => item.id === values[0]);
      return media ? { ...media } : null;
    }
    return null;
  }

  all(sql: string, values: unknown[]): Row[] {
    if (sql.includes('FROM bug_reports WHERE reporter_id = ?')) {
      return this.reports.filter(item => item.reporter_id === values[0])
        .sort((a, b) => b.created_at - a.created_at);
    }
    if (sql.includes('FROM bug_report_attachments a JOIN media_blobs')) {
      const reportId = values[0];
      return this.attachments.filter(item => item.report_id === reportId).map(item => {
        const media = this.media.find(source => source.id === item.media_id);
        return {
          id: item.id,
          media_id: item.media_id,
          mime_type: media?.mime_type || 'image/jpeg',
          file_size: media?.file_size || 0,
        };
      });
    }
    return [];
  }

  async run(sql: string, values: unknown[]) {
    this.calls += 1;
    if (sql.startsWith('INSERT INTO bug_reports')) {
      const [id, reporter_id, client_request_id, category, title, description,
        reproduction_steps, safe_metadata_json, status, severity, created_at, updated_at] = values as any[];
      this.reports.push({
        id, reporter_id, client_request_id, category, title, description,
        reproduction_steps, safe_metadata_json, status, severity, created_at, updated_at,
        owner_notes: 'internal note', assigned_to: 'owner_1',
      });
      return { meta: { changes: 1 } };
    }
    if (sql.startsWith('INSERT INTO bug_report_attachments')) {
      const [id, report_id, media_id, uploaded_by, created_at] = values as any[];
      this.attachments.push({ id, report_id, media_id, uploaded_by, created_at });
      return { meta: { changes: 1 } };
    }
    return { meta: { changes: 1 } };
  }
}

const reporter: UserContext = {
  userId: 'student_1',
  phoneNumber: '777000001',
  fullName: 'محمد علي حسن',
  gradeId: 9,
  sectionId: 'A',
  role: 'STUDENT',
  defaultGroupId: 'class_9_A',
};

function reportRequest(body: Record<string, unknown>) {
  return new Request('https://tanweer.test/api/v1/bug-reports', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
}

function validBody(overrides: Record<string, unknown> = {}) {
  return {
    clientRequestId: 'client-request-0001',
    category: 'UI',
    title: 'زر الحفظ لا يستجيب',
    description: 'عند الضغط على زر الحفظ في صفحة الدرس لا يحدث أي شيء.',
    reproductionSteps: 'افتح درساً ثم اضغط حفظ مرتين.',
    metadata: {
      appVersion: '2.1.0',
      buildNumber: '210',
      manufacturer: 'Lenovo',
      model: 'Test Device',
      androidVersion: '14',
      locale: 'ar-YE',
      screenName: 'LessonEditor',
      occurredAt: Date.now(),
    },
    ...overrides,
  };
}

describe('Private application bug reports', () => {
  it('creates a private report with a NEW status and a strict safe metadata snapshot', async () => {
    const db = new FakeBugDb();
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody()),
      { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(201);
    expect(body.success).toBe(true);
    expect(body.report.status).toBe('NEW');
    expect(db.reports).toHaveLength(1);
    expect(db.reports[0].reporter_id).toBe(reporter.userId);
    expect(JSON.parse(db.reports[0].safe_metadata_json).model).toBe('Test Device');
  });

  it('returns the previous report on retries without creating a duplicate', async () => {
    const db = new FakeBugDb();
    const first = await handleCreateBugReport(reporter, reportRequest(validBody()), { DB: db } as unknown as Env);
    expect(first.status).toBe(201);
    const callsBeforeRetry = db.calls;
    const second = await handleCreateBugReport(reporter, reportRequest(validBody()), { DB: db } as unknown as Env);
    const body = await second.json() as any;
    expect(second.status).toBe(200);
    expect(body.duplicate).toBe(true);
    expect(db.reports).toHaveLength(1);
    expect(db.calls).toBe(callsBeforeRetry);
  });

  it('limits report creation to five per hour after idempotency is checked', async () => {
    const db = new FakeBugDb();
    db.rateCount = 5;
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody({ clientRequestId: 'client-request-0002' })),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(429);
    expect(db.reports).toHaveLength(0);
  });

  it('rejects unknown metadata fields such as tokens or chat data', async () => {
    const db = new FakeBugDb();
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody({ metadata: { model: 'Test', accessToken: 'secret', chatText: 'private' } })),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(422);
    expect(db.reports).toHaveLength(0);
  });

  it('rejects unsupported categories, short descriptions and invalid titles', async () => {
    const db = new FakeBugDb();
    const invalidBodies = [
      validBody({ category: 'ACADEMIC_ISSUE' }),
      validBody({ title: 'UI' }),
      validBody({ description: 'خطأ' }),
    ];
    for (const value of invalidBodies) {
      const response = await handleCreateBugReport(reporter, reportRequest(value), { DB: db } as unknown as Env);
      expect(response.status).toBe(422);
    }
    expect(db.reports).toHaveLength(0);
  });

  it('rejects an attachment not uploaded by the reporter', async () => {
    const db = new FakeBugDb();
    db.media.push({
      id: 'med_private_1',
      uploaded_by: 'another_user',
      mime_type: 'image/png',
      file_size: 5000,
    });
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody({ mediaId: 'med_private_1' })),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
    expect(db.reports).toHaveLength(0);
    expect(db.attachments).toHaveLength(0);
  });

  it('rejects a non-image or oversized attachment even when the reporter owns it', async () => {
    const db = new FakeBugDb();
    db.media.push({
      id: 'med_document_1',
      uploaded_by: reporter.userId,
      mime_type: 'application/pdf',
      file_size: 5_000_000,
    });
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody({ mediaId: 'med_document_1' })),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(422);
    expect(db.reports).toHaveLength(0);
  });

  it('attaches an owned screenshot and records its uploader separately', async () => {
    const db = new FakeBugDb();
    db.media.push({
      id: 'med_owned_1',
      uploaded_by: reporter.userId,
      mime_type: 'image/png',
      file_size: 20_000,
    });
    const response = await handleCreateBugReport(
      reporter,
      reportRequest(validBody({ mediaId: 'med_owned_1' })),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(201);
    expect(db.attachments).toHaveLength(1);
    expect(db.attachments[0].uploaded_by).toBe(reporter.userId);
    expect(db.attachments[0].media_id).toBe('med_owned_1');
  });

  it('lists only reports belonging to the authenticated user and never exposes owner notes', async () => {
    const db = new FakeBugDb();
    db.reports.push(
      {
        id: 'bug_1', reporter_id: reporter.userId, client_request_id: 'c1',
        category: 'UI', title: 'بلاغي', description: 'وصف طويل للمشكلة يكفي الحد الأدنى.',
        reproduction_steps: null, safe_metadata_json: '{}', status: 'NEW',
        severity: 'NORMAL', owner_notes: 'private owner note', assigned_to: 'owner_1',
        created_at: 10, updated_at: 10, resolved_at: null,
      },
      {
        id: 'bug_2', reporter_id: 'other_user', client_request_id: 'c2',
        category: 'CRASH', title: 'بلاغ شخص آخر', description: 'وصف طويل للمشكلة يكفي الحد الأدنى.',
        reproduction_steps: null, safe_metadata_json: '{}', status: 'NEW',
        severity: 'NORMAL', owner_notes: 'other note', assigned_to: 'owner_1',
        created_at: 20, updated_at: 20, resolved_at: null,
      }
    );
    const response = await handleGetMyBugReports(reporter, { DB: db } as unknown as Env);
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.reports).toHaveLength(1);
    expect(body.reports[0].id).toBe('bug_1');
    expect(body.reports[0].ownerNotes).toBeUndefined();
    expect(body.reports[0].assignedTo).toBeUndefined();
  });
});
