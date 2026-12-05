import { describe, expect, it } from 'vitest';
import type { Env, UserContext } from '../src/env';
import { handleSearchGroupMessages } from '../src/services/chat';

type SearchCall = { sql: string; params: unknown[] };

class GroupSearchDb {
  readonly firstCalls: SearchCall[] = [];
  readonly allCalls: SearchCall[] = [];
  rows: any[] = [];
  memberActive = true;
  failSearch = false;

  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const statement = {
      bind(...values: unknown[]) {
        params = values;
        return statement;
      },
      async first<T = unknown>(): Promise<T | null> {
        db.firstCalls.push({ sql, params });
        if (sql.includes("FROM group_members")) {
          return (db.memberActive ? { role: 'STUDENT', status: 'ACTIVE' } : null) as T | null;
        }
        return null;
      },
      async all<T = unknown>(): Promise<{ results: T[] }> {
        db.allCalls.push({ sql, params });
        if (db.failSearch) throw new Error('simulated D1 failure');
        return { results: db.rows as T[] };
      },
      async run() {
        return { success: true, meta: { changes: 0 } };
      },
    };
    return statement;
  }
}

const member: UserContext = {
  userId: 'student-a',
  phoneNumber: '700000001',
  fullName: 'Student A',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
};

function makeEnv(db: GroupSearchDb, rateStatus = 200, rateAllowed = true): Env {
  const stub = {
    async fetch() {
      return new Response(JSON.stringify({ allowed: rateAllowed }), {
        status: rateStatus,
        headers: { 'Content-Type': 'application/json' },
      });
    },
  };
  return {
    DB: db as unknown as D1Database,
    CHAT: {
      idFromName: (_name: string) => 'group-chat-test',
      get: (_id: unknown) => stub,
    } as unknown as DurableObjectNamespace,
  } as Env;
}

function searchRequest(query: string): Request {
  return new Request('https://tanweer.test/api/v1/groups/group-a/messages/search?' + query);
}

describe('group chat history search', () => {
  it('searches only the selected group and applies escaped text, attachment, sender and date filters', async () => {
    const db = new GroupSearchDb();
    db.rows = [
      { id: 'm-3', group_id: 'group-a', sender_id: 'student-b', sender_name: 'B', sender_grade_section: '10/A', text: 'math result', timestamp: 300, message_type: 'USER' },
      { id: 'm-2', group_id: 'group-a', sender_id: 'student-b', sender_name: 'B', sender_grade_section: '10/A', text: '', timestamp: 200, message_type: 'USER', attachment_id: 'a-1', attachment_file_name: 'math worksheet.pdf', attachment_mime_type: 'application/pdf', attachment_file_size: 1200 },
      { id: 'm-1', group_id: 'group-a', sender_id: 'student-b', sender_name: 'B', sender_grade_section: '10/A', text: 'older math result', timestamp: 100, message_type: 'USER' },
    ];

    const response = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math%25_%5C&senderId=student-b&from=100&to=300&limit=2'),
      makeEnv(db),
    );

    expect(response.status).toBe(200);
    const body = await response.json() as any;
    expect(body.success).toBe(true);
    expect(body.groupId).toBe('group-a');
    expect(body.results).toHaveLength(2);
    expect(body.results[0].id).toBe('m-3');
    expect(body.results[1]).toMatchObject({
      id: 'm-2',
      attachmentId: 'a-1',
      attachmentFileName: 'math worksheet.pdf',
    });
    expect(body.nextCursor).toEqual({ beforeTimestamp: 200, beforeId: 'm-2' });

    expect(db.firstCalls[0].sql).toContain("status = 'ACTIVE'");
    expect(db.firstCalls[0].params).toEqual(['group-a', 'student-a']);

    const query = db.allCalls[0];
    expect(query.sql).toContain('m.group_id = ?');
    expect(query.sql).toContain('m.deleted_at IS NULL');
    expect(query.sql).toContain('group_chat_attachments');
    expect(query.sql).toContain("COALESCE(m.text, '') LIKE ? ESCAPE");
    expect(query.sql).toContain("COALESCE(a.file_name, '') LIKE ? ESCAPE");
    expect(query.sql).toContain('m.sender_id = ?');
    expect(query.sql).toContain('m.timestamp >= ?');
    expect(query.sql).toContain('m.timestamp <= ?');
    expect(query.sql).toContain('ORDER BY m.timestamp DESC, m.id DESC');
    expect(query.params[0]).toBe('group-a');
    expect(query.params[1]).toBe('%math\\%\\_\\\\%');
    expect(query.params[2]).toBe(query.params[1]);
    expect(query.params.slice(3, 6)).toEqual(['student-b', 100, 300]);
    expect(query.params.at(-1)).toBe(3);
  });

  it('rejects a user who is no longer an active member before running a search', async () => {
    const db = new GroupSearchDb();
    db.memberActive = false;

    const response = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=homework'),
      makeEnv(db),
    );

    expect(response.status).toBe(403);
    expect(db.firstCalls).toHaveLength(1);
    expect(db.allCalls).toHaveLength(0);
  });

  it('rejects invalid query lengths and malformed date ranges before searching', async () => {
    const db = new GroupSearchDb();

    const shortQuery = await handleSearchGroupMessages('group-a', member, searchRequest('q=x'), makeEnv(db));
    expect(shortQuery.status).toBe(422);

    const invalidRange = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math&from=300&to=100'),
      makeEnv(db),
    );
    expect(invalidRange.status).toBe(422);

    const invalidCursor = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math&beforeTimestamp=200'),
      makeEnv(db),
    );
    expect(invalidCursor.status).toBe(422);
    expect(db.allCalls).toHaveLength(0);
  });

  it('uses a stable timestamp-and-id cursor for subsequent pages', async () => {
    const db = new GroupSearchDb();
    db.rows = [
      { id: 'm-10', group_id: 'group-a', sender_id: 'student-b', sender_name: 'B', text: 'math', timestamp: 500, message_type: 'USER' },
    ];

    const response = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math&beforeTimestamp=700&beforeId=m-20&limit=10'),
      makeEnv(db),
    );

    expect(response.status).toBe(200);
    expect(db.allCalls[0].sql).toContain('(m.timestamp < ? OR (m.timestamp = ? AND m.id < ?))');
    expect(db.allCalls[0].params.slice(-4)).toEqual([700, 700, 'm-20', 11]);
    const body = await response.json() as any;
    expect(body.nextCursor).toBeNull();
  });

  it('enforces the group chat action rate limit and fails closed when it is unavailable', async () => {
    const limitedDb = new GroupSearchDb();
    const limited = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math'),
      makeEnv(limitedDb, 429, false),
    );
    expect(limited.status).toBe(429);
    expect(limitedDb.allCalls).toHaveLength(0);

    const unavailableDb = new GroupSearchDb();
    const unavailable = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math'),
      makeEnv(unavailableDb, 503, false),
    );
    expect(unavailable.status).toBe(503);
    expect(unavailableDb.allCalls).toHaveLength(0);
  });

  it('returns a safe service error when D1 search fails', async () => {
    const db = new GroupSearchDb();
    db.failSearch = true;
    const response = await handleSearchGroupMessages(
      'group-a',
      member,
      searchRequest('q=math'),
      makeEnv(db),
    );
    expect(response.status).toBe(503);
  });
});