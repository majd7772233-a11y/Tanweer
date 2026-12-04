import { describe, expect, it } from 'vitest';
import type { Env, UserContext } from '../src/env';
import { handleSetGroupMessagePin } from '../src/services/chat';

type PinRow = { pinnedBy: string; pinnedAt: number };
type SqlCall = { sql: string; params: unknown[] };

class PinActionDb {
  memberActive = true;
  memberRole = 'TEACHER';
  globalRole = 'STUDENT';
  messageExists = true;
  readonly pins = new Map<string, PinRow>();
  readonly firstCalls: SqlCall[] = [];
  readonly runCalls: SqlCall[] = [];
  systemEvents = 0;

  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const statement = {
      bind(...values: unknown[]) { params = values; return statement; },
      async first<T = unknown>(): Promise<T | null> {
        db.firstCalls.push({ sql, params });
        if (sql.includes('SELECT role, status FROM group_members')) {
          return (db.memberActive ? { role: db.memberRole, status: 'ACTIVE' } : null) as T | null;
        }
        if (sql.includes('SELECT id FROM chat_messages')) {
          return (db.messageExists ? { id: String(params[0]) } : null) as T | null;
        }
        if (sql.includes('JOIN users u')) {
          return (db.memberActive ? { member_role: db.memberRole, global_role: db.globalRole } : null) as T | null;
        }
        if (sql.includes('SELECT pinned_at FROM chat_message_pins')) {
          const key = `${String(params[0])}:${String(params[1])}`;
          const row = db.pins.get(key);
          return (row ? { pinned_at: row.pinnedAt } : null) as T | null;
        }
        return null;
      },
      async all<T = unknown>(): Promise<{ results: T[] }> { return { results: [] }; },
      async run() {
        db.runCalls.push({ sql, params });
        if (sql.includes('INSERT OR IGNORE INTO chat_message_pins')) {
          const groupId = String(params[0]);
          const messageId = String(params[1]);
          const key = `${groupId}:${messageId}`;
          const count = Array.from(db.pins.keys()).filter(item => item.startsWith(`${groupId}:`)).length;
          if (db.pins.has(key) || count >= 5) return { success: true, meta: { changes: 0 } };
          db.pins.set(key, { pinnedBy: String(params[2]), pinnedAt: Number(params[3]) });
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.includes('DELETE FROM chat_message_pins')) {
          const key = `${String(params[0])}:${String(params[1])}`;
          const changed = db.pins.delete(key);
          return { success: true, meta: { changes: changed ? 1 : 0 } };
        }
        if (sql.includes('INSERT INTO chat_group_events')) {
          db.systemEvents += 1;
          return { success: true, meta: { changes: 1 } };
        }
        return { success: true, meta: { changes: 1 } };
      },
    };
    return statement;
  }
}

const teacher: UserContext = {
  userId: 'teacher-a', phoneNumber: '700000001', fullName: 'Teacher A',
  gradeId: 10, sectionId: 'A', role: 'TEACHER',
};
const student: UserContext = {
  userId: 'student-a', phoneNumber: '700000002', fullName: 'Student A',
  gradeId: 10, sectionId: 'A', role: 'STUDENT',
};

function makeEnv(db: PinActionDb, rateStatus = 200, rateAllowed = true) {
  const broadcasts: any[] = [];
  const rateRequests: any[] = [];
  const stub = {
    async fetch(request: Request) {
      const path = new URL(request.url).pathname;
      if (path === '/rate-limit') {
        rateRequests.push(JSON.parse(await request.text()));
        return new Response(JSON.stringify({ allowed: rateAllowed }), {
          status: rateStatus, headers: { 'Content-Type': 'application/json' },
        });
      }
      if (path === '/broadcast') {
        broadcasts.push(JSON.parse(await request.text()));
        return new Response(JSON.stringify({ success: true }), {
          status: 200, headers: { 'Content-Type': 'application/json' },
        });
      }
      return new Response('Not found', { status: 404 });
    },
  };
  const env = {
    DB: db as unknown as D1Database,
    CHAT: {
      idFromName: (_name: string) => 'group-pin-action-test',
      get: (_id: unknown) => stub,
    } as unknown as DurableObjectNamespace,
  } as Env;
  return { env, broadcasts, rateRequests };
}

function pinRequest(pinned: boolean): Request {
  return new Request('https://local.test/api/v1/groups/group-a/messages/message-a/pin', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ pinned }),
  });
}

async function bodyOf(response: Response): Promise<any> {
  return await response.json() as any;
}

describe('group chat pin actions', () => {
  it('allows a teacher to pin and returns the canonical timestamp with system and realtime events', async () => {
    const db = new PinActionDb();
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), io.env);
    const body = await bodyOf(response);

    expect(response.status).toBe(200);
    expect(body).toMatchObject({ success: true, groupId: 'group-a', messageId: 'message-a', isPinned: true, unchanged: false });
    expect(typeof body.pinnedAt).toBe('number');
    expect(db.pins.get('group-a:message-a')?.pinnedAt).toBe(body.pinnedAt);
    expect(db.systemEvents).toBe(1);
    expect(io.rateRequests).toEqual([{ userId: 'teacher-a' }]);
    expect(io.broadcasts.map(event => event.type)).toEqual(['system_event', 'message_pin_update']);
    expect(io.broadcasts[1]).toMatchObject({ groupId: 'group-a', messageId: 'message-a', isPinned: true, pinnedAt: body.pinnedAt });
  });

  it('allows the concealed global owner role without exposing that role in the API response', async () => {
    const db = new PinActionDb();
    db.memberActive = false;
    const io = makeEnv(db);
    const owner: UserContext = { ...teacher, userId: 'internal-owner', role: 'SYSTEM_OWNER' };
    const response = await handleSetGroupMessagePin('group-a', 'message-a', owner, pinRequest(true), io.env);
    const body = await bodyOf(response);

    expect(response.status).toBe(200);
    expect(body).toMatchObject({ success: true, isPinned: true });
    expect(JSON.stringify(body)).not.toContain('SYSTEM_OWNER');
    expect(db.firstCalls.some(call => call.sql.includes('JOIN users u'))).toBe(false);
  });
  it('rejects a student from pinning before consuming the rate limit or writing', async () => {
    const db = new PinActionDb();
    db.memberRole = 'STUDENT';
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', student, pinRequest(true), io.env);
    expect(response.status).toBe(403);
    expect(io.rateRequests).toHaveLength(0);
    expect(db.runCalls.some(call => call.sql.includes('INSERT OR IGNORE INTO chat_message_pins'))).toBe(false);
  });

  it('rejects an inactive member before loading the message or pins', async () => {
    const db = new PinActionDb();
    db.memberActive = false;
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), io.env);
    expect(response.status).toBe(403);
    expect(db.firstCalls.some(call => call.sql.includes('FROM chat_messages'))).toBe(false);
    expect(io.rateRequests).toHaveLength(0);
  });

  it('enforces the five-pin group limit without writing a system event', async () => {
    const db = new PinActionDb();
    for (let index = 1; index <= 5; index += 1) {
      db.pins.set(`group-a:existing-${index}`, { pinnedBy: 'teacher-a', pinnedAt: index });
    }
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), io.env);
    expect(response.status).toBe(409);
    expect((await bodyOf(response)).error.code).toBe('PIN_LIMIT_REACHED');
    expect(db.pins.size).toBe(5);
    expect(db.systemEvents).toBe(0);
    expect(io.broadcasts).toHaveLength(0);
  });

  it('treats retrying an existing pin as idempotent and preserves its original pinnedAt', async () => {
    const db = new PinActionDb();
    db.pins.set('group-a:message-a', { pinnedBy: 'teacher-a', pinnedAt: 777 });
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), io.env);
    expect(response.status).toBe(200);
    expect(await bodyOf(response)).toMatchObject({ success: true, isPinned: true, pinnedAt: 777, unchanged: true });
    expect(db.systemEvents).toBe(0);
    expect(io.broadcasts).toHaveLength(0);
  });

  it('unpins a message and publishes the corresponding system event', async () => {
    const db = new PinActionDb();
    db.pins.set('group-a:message-a', { pinnedBy: 'teacher-a', pinnedAt: 777 });
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(false), io.env);
    expect(response.status).toBe(200);
    expect(await bodyOf(response)).toMatchObject({ success: true, isPinned: false, pinnedAt: null, unchanged: false });
    expect(db.pins.has('group-a:message-a')).toBe(false);
    expect(db.systemEvents).toBe(1);
    expect(io.broadcasts.map(event => event.type)).toEqual(['system_event', 'message_pin_update']);
  });

  it('fails closed when the action rate limiter rejects or is unavailable', async () => {
    const limitedDb = new PinActionDb();
    const limitedIo = makeEnv(limitedDb, 429, false);
    const limited = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), limitedIo.env);
    expect(limited.status).toBe(429);
    expect(limitedDb.runCalls.some(call => call.sql.includes('INSERT OR IGNORE INTO chat_message_pins'))).toBe(false);

    const unavailableDb = new PinActionDb();
    const unavailableIo = makeEnv(unavailableDb, 503, false);
    const unavailable = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), unavailableIo.env);
    expect(unavailable.status).toBe(503);
    expect(unavailableDb.runCalls.some(call => call.sql.includes('INSERT OR IGNORE INTO chat_message_pins'))).toBe(false);
  });

  it('rejects missing, deleted, or cross-group messages', async () => {
    const db = new PinActionDb();
    db.messageExists = false;
    const io = makeEnv(db);
    const response = await handleSetGroupMessagePin('group-a', 'message-a', teacher, pinRequest(true), io.env);
    expect(response.status).toBe(404);
    expect(io.rateRequests).toHaveLength(0);
    expect(db.runCalls.some(call => call.sql.includes('INSERT OR IGNORE INTO chat_message_pins'))).toBe(false);
  });
});