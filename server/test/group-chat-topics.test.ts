import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  handleCloseGroupChatTopic,
  handleCreateGroupChatTopic,
  handleGetGroupChatTopics,
  validateGroupChatTopicTitle,
} from '../src/services/groupChatTopics';

function makeUser(userId = 'member-1', role = 'STUDENT'): UserContext {
  return {
    userId,
    phoneNumber: '777000001',
    fullName: 'Topic Test Member',
    gradeId: 10,
    sectionId: 'A',
    role,
  };
}

class TopicDb {
  activeMember = true;
  canWrite = true;
  rootExists = true;
  existingTopic: { id: string } | null = null;
  topicRows: any[] = [];
  creatorId = 'member-1';
  memberRole = 'STUDENT';
  inserted: unknown[][] = [];
  updates: unknown[][] = [];

  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const statement = {
      sql,
      get params() { return params; },
      bind(...values: unknown[]) { params = values; return statement; },
      async first<T = unknown>(): Promise<T | null> {
        const normalized = sql.replace(/\s+/g, ' ');
        if (normalized.includes('SELECT g.chat_policy, gm.role AS member_role')) {
          return db.activeMember
            ? ({ chat_policy: db.canWrite ? 'MEMBERS' : 'STAFF_ONLY', member_role: db.memberRole, global_role: 'STUDENT' } as T)
            : null;
        }
        if (normalized.includes('FROM group_members WHERE group_id = ?')) {
          return db.activeMember ? ({ role: db.memberRole, status: 'ACTIVE' } as T) : null;
        }
        if (normalized.includes('SELECT id, sender_name, text FROM chat_messages')) {
          return db.rootExists && params[0] === 'root-1' && params[1] === 'group-1'
            ? ({ id: 'root-1', sender_name: 'Root Sender', text: 'Original group message' } as T)
            : null;
        }
        if (normalized.includes('SELECT id FROM group_chat_topics WHERE group_id = ? AND root_message_id = ?')) {
          return db.existingTopic as T | null;
        }
        if (normalized.includes('SELECT t.created_by, gm.role AS member_role')) {
          return db.activeMember
            ? ({ created_by: db.creatorId, member_role: db.memberRole } as T)
            : null;
        }
        return null;
      },
      async all<T = unknown>() {
        if (sql.includes('FROM group_chat_topics t')) return { results: db.topicRows as T[] };
        return { results: [] as T[] };
      },
      async run() {
        if (sql.includes('INSERT INTO group_chat_topics')) db.inserted.push(params);
        if (sql.includes('UPDATE group_chat_topics')) db.updates.push(params);
        return { success: true, meta: { changes: 1 } };
      },
    };
    return statement;
  }
}

function makeEnv(db: TopicDb): Env {
  const stub = {
    async fetch(request: Request) {
      if (new URL(request.url).pathname === '/rate-limit') {
        return new Response(JSON.stringify({ success: true, allowed: true }), {
          status: 200, headers: { 'Content-Type': 'application/json' },
        });
      }
      return new Response(JSON.stringify({ success: true }), { status: 200 });
    },
  };
  return {
    DB: db as any,
    CHAT: { idFromName: (_name: string) => 'test', get: (_id: unknown) => stub } as any,
  } as Env;
}

function createRequest(title: unknown, rootMessageId: unknown = 'root-1'): Request {
  return new Request('https://tanweer.test/api/v1/groups/group-1/topics', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ title, rootMessageId }),
  });
}

describe('phase 6.7 group chat topics', () => {
  it('normalizes valid titles and rejects blank, short, oversized or non-string values', () => {
    expect(validateGroupChatTopicTitle('  Algebra   revision  ')).toEqual({ valid: true, title: 'Algebra revision' });
    expect(validateGroupChatTopicTitle('  ')).toEqual({ valid: false, code: 'INVALID_TOPIC_TITLE' });
    expect(validateGroupChatTopicTitle('ab')).toEqual({ valid: false, code: 'INVALID_TOPIC_TITLE' });
    expect(validateGroupChatTopicTitle('x'.repeat(81))).toEqual({ valid: false, code: 'INVALID_TOPIC_TITLE' });
    expect(validateGroupChatTopicTitle(42)).toEqual({ valid: false, code: 'INVALID_TOPIC_TITLE' });
  });

  it('requires active group membership before listing topics', async () => {
    const db = new TopicDb();
    db.activeMember = false;
    const response = await handleGetGroupChatTopics('group-1', makeUser(), makeEnv(db));
    expect(response.status).toBe(403);
  });

  it('creates a topic anchored to an existing main-timeline message and returns its root preview', async () => {
    const db = new TopicDb();
    const response = await handleCreateGroupChatTopic('group-1', makeUser(), createRequest('  Algebra   revision  '), makeEnv(db));
    const body = await response.json() as any;
    expect(response.status).toBe(201);
    expect(body.topic.groupId).toBe('group-1');
    expect(body.topic.rootMessageId).toBe('root-1');
    expect(body.topic.title).toBe('Algebra revision');
    expect(body.topic.rootSenderName).toBe('Root Sender');
    expect(body.topic.rootText).toBe('Original group message');
    expect(db.inserted).toHaveLength(1);
    expect(db.inserted[0]).toContain('root-1');
  });

  it('rejects missing root messages and duplicate root threads without inserting another topic', async () => {
    const missingDb = new TopicDb();
    missingDb.rootExists = false;
    const missing = await handleCreateGroupChatTopic('group-1', makeUser(), createRequest('Valid title'), makeEnv(missingDb));
    expect(missing.status).toBe(404);
    expect(missingDb.inserted).toHaveLength(0);

    const duplicateDb = new TopicDb();
    duplicateDb.existingTopic = { id: 'topic-existing' };
    // Simulate a unique-key collision when insertion races an existing topic.
    const originalPrepare = duplicateDb.prepare.bind(duplicateDb);
    duplicateDb.prepare = ((sql: string) => {
      const statement = originalPrepare(sql);
      if (sql.includes('INSERT INTO group_chat_topics')) {
        const wrapper: any = {
          sql,
          bind(...values: unknown[]) { statement.bind(...values); return wrapper; },
          async run() { throw new Error('UNIQUE constraint failed: group_chat_topics.group_id, group_chat_topics.root_message_id'); },
        };
        return wrapper;
      }
      return statement;
    }) as any;
    const duplicate = await handleCreateGroupChatTopic('group-1', makeUser(), createRequest('Valid title'), makeEnv(duplicateDb));
    expect(duplicate.status).toBe(409);
    expect((await duplicate.json() as any).error.code).toBe('TOPIC_ALREADY_EXISTS');
  });

  it('rejects writes when the group chat policy is staff-only', async () => {
    const db = new TopicDb();
    db.canWrite = false;
    const response = await handleCreateGroupChatTopic('group-1', makeUser(), createRequest('Valid title'), makeEnv(db));
    expect(response.status).toBe(403);
    expect(db.inserted).toHaveLength(0);
  });

  it('lists topics with activity, root preview and message counts', async () => {
    const db = new TopicDb();
    db.topicRows = [{
      id: 'topic-1', group_id: 'group-1', root_message_id: 'root-1', title: 'Algebra',
      created_by: 'member-1', created_at: 10, last_activity_at: 25, closed_at: null,
      root_sender_name: 'Root Sender', root_text: 'Original group message', message_count: 4,
    }];
    const response = await handleGetGroupChatTopics('group-1', makeUser(), makeEnv(db));
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.topics).toHaveLength(1);
    expect(body.topics[0]).toMatchObject({
      id: 'topic-1', groupId: 'group-1', rootMessageId: 'root-1',
      messageCount: 4, rootSenderName: 'Root Sender', rootText: 'Original group message',
    });
  });

  it('allows the topic creator to close a topic and denies other ordinary members', async () => {
    const creatorDb = new TopicDb();
    const creatorResponse = await handleCloseGroupChatTopic('group-1', 'topic-1', makeUser(), makeEnv(creatorDb));
    expect(creatorResponse.status).toBe(200);
    expect(creatorDb.updates).toHaveLength(1);

    const memberDb = new TopicDb();
    memberDb.creatorId = 'other-member';
    const memberResponse = await handleCloseGroupChatTopic('group-1', 'topic-1', makeUser(), makeEnv(memberDb));
    expect(memberResponse.status).toBe(403);
    expect(memberDb.updates).toHaveLength(0);
  });
});