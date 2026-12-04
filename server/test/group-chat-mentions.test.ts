import { describe, expect, it } from 'vitest';
import { Env } from '../src/env';
import { isSamePersistedChatMessage, validateGroupChatMentionSelection } from '../src/services/chat';

class MentionRosterDb {
  rows = [
    { user_id: 'student-2', full_name: 'Alya Saleh' },
    { user_id: 'student-3', full_name: 'Nour Ahmed' },
  ];
  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const statement = {
      bind(...values: unknown[]) { params = values; return statement; },
      async all<T = unknown>() {
        const selectedIds = new Set(params.slice(1).map(String));
        return { results: db.rows.filter((row) => selectedIds.has(row.user_id)) as T[] };
      },
    };
    return statement;
  }
}

function makeEnv(db = new MentionRosterDb()): Env {
  return { DB: db as unknown as D1Database, CHAT: {} as DurableObjectNamespace };
}

describe('phase 6.5 group chat mentions', () => {
  it('accepts an empty selection without a database roundtrip', async () => {
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', 'Hello', undefined);
    expect(result).toEqual({ valid: true, userIds: [] });
  });

  it('limits a message to ten unique recipients', async () => {
    const ids = Array.from({ length: 11 }, (_, index) => `member-${index}`);
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', '@x', ids);
    expect(result.valid).toBe(false);
  });

  it('rejects duplicate and malformed account IDs', async () => {
    const duplicate = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', '@Alya Saleh', ['student-2', 'student-2']);
    const malformed = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', '@Alya Saleh', [null]);
    expect(duplicate.valid).toBe(false);
    expect(malformed.valid).toBe(false);
  });

  it('rejects users outside the active group roster', async () => {
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', '@Unknown', ['not-a-member']);
    expect(result.valid).toBe(false);
  });

  it('does not allow a sender to mention their own account', async () => {
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'student-2', '@Alya Saleh', ['student-2']);
    expect(result.valid).toBe(false);
  });

  it('requires the selected member display name to appear in the message', async () => {
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', '@Nour Ahmed', ['student-2']);
    expect(result.valid).toBe(false);
  });

  it('accepts matching active member tokens and preserves roster identity', async () => {
    const result = await validateGroupChatMentionSelection(makeEnv(), 'group-1', 'sender', 'Please review @Alya Saleh and @Nour Ahmed', ['student-2', 'student-3']);
    expect(result).toEqual({ valid: true, userIds: ['student-2', 'student-3'] });
  });
});
describe('group message mention recipient identity', () => {
  const stored = {
    group_id: 'group-1',
    sender_id: 'sender',
    text: 'Please review @Alya Saleh',
    timestamp: 123,
    reply_to_message_id: null,
    mention_user_ids_json: '["student-2"]',
  };

  it('accepts an exact retry with the same canonical mention recipient set', () => {
    expect(isSamePersistedChatMessage(stored, {
      groupId: 'group-1', senderId: 'sender', text: stored.text,
      replyToMessageId: null, mentionUserIdsJson: '["student-2"]',
    })).toBe(true);
  });

  it('rejects reusing a message ID with a different mention recipient set', () => {
    expect(isSamePersistedChatMessage(stored, {
      groupId: 'group-1', senderId: 'sender', text: stored.text,
      replyToMessageId: null, mentionUserIdsJson: '["student-3"]',
    })).toBe(false);
  });
});
