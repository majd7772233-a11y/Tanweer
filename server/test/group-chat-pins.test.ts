import { describe, expect, it } from 'vitest';
import type { Env, UserContext } from '../src/env';
import { handleGetGroupMessagePins } from '../src/services/chat';

type SqlCall = { sql: string; params: unknown[] };

class PinListDb {
  readonly firstCalls: SqlCall[] = [];
  readonly allCalls: SqlCall[] = [];
  memberActive = true;
  failPins = false;
  rows: any[] = [];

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
        if (sql.includes('FROM group_members')) {
          return (db.memberActive ? { role: 'STUDENT', status: 'ACTIVE' } : null) as T | null;
        }
        return null;
      },
      async all<T = unknown>(): Promise<{ results: T[] }> {
        db.allCalls.push({ sql, params });
        if (db.failPins) throw new Error('simulated pins query failure');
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

function makeEnv(db: PinListDb, rateStatus = 200, allowed = true): Env {
  const stub = {
    async fetch() {
      return new Response(JSON.stringify({ allowed }), {
        status: rateStatus,
        headers: { 'Content-Type': 'application/json' },
      });
    },
  };
  return {
    DB: db as unknown as D1Database,
    CHAT: {
      idFromName: (_name: string) => 'group-pin-test',
      get: (_id: unknown) => stub,
    } as unknown as DurableObjectNamespace,
  } as Env;
}

describe('group chat pinned message list', () => {
  it('returns the selected group pins in pin-time order, including old messages outside normal history', async () => {
    const db = new PinListDb();
    db.rows = [
      { id: 'old-message-1', group_id: 'group-a', sender_id: 'teacher-1', sender_name: 'Teacher', sender_grade_section: '10/A', text: 'Exam schedule', timestamp: 100, message_type: 'USER', pinned_by: 'teacher-1', pinned_at: 900 },
      { id: 'old-message-2', group_id: 'group-a', sender_id: 'teacher-1', sender_name: 'Teacher', sender_grade_section: '10/A', text: 'Study notes', timestamp: 90, message_type: 'USER', pinned_by: 'teacher-1', pinned_at: 800 },
    ];

    const response = await handleGetGroupMessagePins('group-a', member, makeEnv(db));
    expect(response.status).toBe(200);
    const body = await response.json() as any;
    expect(body).toMatchObject({ success: true, groupId: 'group-a', count: 2, maxPins: 5 });
    expect(body.pins.map((pin: any) => pin.id)).toEqual(['old-message-1', 'old-message-2']);
    expect(body.pins[0]).toMatchObject({
      isPinned: true,
      pinnedBy: 'teacher-1',
      pinnedAt: 900,
    });

    expect(db.firstCalls).toHaveLength(1);
    expect(db.firstCalls[0].params).toEqual(['group-a', 'student-a']);
    const query = db.allCalls[0];
    expect(query.params).toEqual(['group-a']);
    expect(query.sql).toContain('FROM chat_message_pins p');
    expect(query.sql).toContain('JOIN chat_messages m ON m.id = p.message_id AND m.group_id = p.group_id');
    expect(query.sql).toContain('m.deleted_at IS NULL');
    expect(query.sql).toContain('ORDER BY p.pinned_at DESC, p.message_id ASC');
    expect(query.sql).toContain('LIMIT 5');
    expect(query.sql).toContain('group_chat_attachments');
  });

  it('rejects users who are no longer active group members before querying pins', async () => {
    const db = new PinListDb();
    db.memberActive = false;

    const response = await handleGetGroupMessagePins('group-a', member, makeEnv(db));
    expect(response.status).toBe(403);
    expect(db.firstCalls).toHaveLength(1);
    expect(db.allCalls).toHaveLength(0);
  });

  it('applies rate limiting and fails closed when the limiter is unavailable', async () => {
    const blocked = new PinListDb();
    const limited = await handleGetGroupMessagePins('group-a', member, makeEnv(blocked, 429, false));
    expect(limited.status).toBe(429);
    expect(blocked.allCalls).toHaveLength(0);

    const unavailable = new PinListDb();
    const failed = await handleGetGroupMessagePins('group-a', member, makeEnv(unavailable, 503, false));
    expect(failed.status).toBe(503);
    expect(unavailable.allCalls).toHaveLength(0);
  });

  it('returns a safe error if the pinned message snapshot cannot be read', async () => {
    const db = new PinListDb();
    db.failPins = true;
    const response = await handleGetGroupMessagePins('group-a', member, makeEnv(db));
    expect(response.status).toBe(503);
  });
});