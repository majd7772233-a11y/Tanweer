import { describe, expect, it } from 'vitest';
import {
  canonicalizePrivateParticipantPair,
  handleCreatePrivateConversation,
  handleListPrivateContacts,
  handleGetPrivateMessages,
  handleMarkPrivateConversationRead,
  handleMarkPrivateConversationUnread,
  handleSearchPrivateMessages,
  handleMarkPrivateMessageDelivered,
  handleUpdatePrivateConversationSettings,
  stablePrivateConversationId,
  handleReportPrivateMessage,
  handleSendPrivateMessage,
  handleUploadPrivateChatAttachment,
  handleGetPrivateChatAttachment,
  handleDeletePrivateChatAttachment,
  isPrivateChatReportReason,
  validatePrivateMessageText,
} from '../src/services/privateChat';
import type { Env, UserContext } from '../src/env';

const alice: UserContext = {
  userId: 'user-alice', phoneNumber: '100', fullName: 'Alice', gradeId: 10, sectionId: 'A', role: 'MEMBER',
};
const conversation = {
  id: 'private-1',
  participant_a_id: 'user-alice',
  participant_b_id: 'user-bob',
  created_at: 100,
  updated_at: 100,
  last_message_at: null,
  peer_user_id: 'user-bob',
};

type Scenario = {
  sharedGroup?: boolean;
  existingConversation?: boolean;
  blocked?: boolean;
  member?: boolean;
  idempotentMessage?: { id: string; body: string; created_at: number } | null;
  reportMessage?: { id: string; conversation_id: string; sender_id: string } | null;
  privateAttachment?: { file_name: string; mime_type: string; file_size: number; data: ArrayBuffer | Uint8Array | number[] } | null;
  attachmentOwner?: { id: string; message_id: string; media_id: string; conversation_id: string } | null;
  globalChatSettings?: {
    notifications_enabled: number;
    quiet_hours_enabled: number;
    quiet_hours_start_minute: number;
    quiet_hours_end_minute: number;
    time_zone: string;
  } | null;
  deliveryMessage?: { id: string; sender_id: string } | null;
  deliveredAt?: number | null;
  existingReport?: { id: string } | null;
  settings?: { muted_until: number | null; archived_at: number | null; last_read_at: number; notifications_enabled: number } | null;
  count?: number;
  rateLimitTrigger?: boolean;
  batchCalls: Array<Array<{ sql: string; params: unknown[] }>>;
  runCalls: Array<{ sql: string; params: unknown[] }>;
  allCalls: Array<{ sql: string; params: unknown[] }>;
};

class FakeStatement {
  private params: unknown[] = [];
  constructor(private readonly sql: string, private readonly scenario: Scenario) {}
  bind(...params: unknown[]) { this.params = params; return this; }
  async first<T>(): Promise<T | null> {
    const q = this.sql;
    const s = this.scenario;
    if (q.includes('FROM group_members mine')) return (s.sharedGroup ? { allowed: 1 } : null) as T | null;
    if (q.includes('FROM private_user_blocks')) return (s.blocked ? { blocked: 1 } : null) as T | null;
    if (q.includes('SELECT 1 AS present FROM private_conversations')) return (s.existingConversation ? { present: 1 } : null) as T | null;
    if (q.includes('CASE WHEN participant_a_id = ? THEN participant_b_id')) {
      return (s.member === false ? null : conversation) as T | null;
    }
    if (q.includes('SELECT participant_a_id, participant_b_id FROM private_conversations')) {
      return (s.member === false ? null : conversation) as T | null;
    }
    if (q.includes('SELECT id, body, created_at FROM private_messages')) return (s.idempotentMessage || null) as T | null;
    if (q.includes('SELECT COUNT(*) AS count FROM private_message_rate_events')) return ({ count: s.count || 0 }) as T;
    if (q.includes('SELECT id, participant_a_id, participant_b_id, created_at')) return (s.existingConversation ? conversation : conversation) as T;
    if (q.includes('SELECT muted_until, archived_at, notifications_enabled')) return (s.settings === undefined ? {
      muted_until: null, archived_at: null, last_read_at: 0, notifications_enabled: 1,
    } : s.settings) as T | null;
    if (q.includes('SELECT m.id, m.sender_id')) return (s.deliveryMessage || null) as T | null;
    if (q.includes('SELECT delivered_at FROM private_message_receipts')) return ({ delivered_at: s.deliveredAt ?? null }) as T;
    if (q.includes('SELECT m.id, m.conversation_id, m.sender_id')) return (s.reportMessage || null) as T | null;
    if (q.includes('SELECT a.id, a.message_id, a.media_id, a.conversation_id')) {
      return (s.attachmentOwner || null) as T | null;
    }
    if (q.includes('FROM private_chat_attachments a') && q.includes('media_blobs')) {
      return (s.privateAttachment || null) as T | null;
    }
    if (q.includes('quiet_hours_enabled') && q.includes('FROM chat_user_settings')) {
      return (s.globalChatSettings || null) as T | null;
    }
    if (q.includes('SELECT id FROM private_message_reports')) {
      const inserted = s.runCalls.find(call => call.sql.includes('INSERT OR IGNORE INTO private_message_reports'));
      return (s.existingReport || (inserted ? { id: inserted.params[0] } : null)) as T | null;
    }
    if (q.includes('SELECT id, conversation_id, sender_id, body, client_nonce')) return ({
      id: 'message-new', conversation_id: 'private-1', sender_id: 'user-alice',
      body: 'Hello', client_nonce: 'nonce-12345', created_at: 500, edited_at: null, deleted_at: null,
    }) as T;
    return null;
  }
  async all<T>(): Promise<{ results: T[] }> {
    this.scenario.allCalls.push({ sql: this.sql, params: this.params });
    return { results: [] };
  }
  async run() {
    this.scenario.runCalls.push({ sql: this.sql, params: this.params });
    return { success: true, meta: { changes: 1 } };
  }
  get captured() { return { sql: this.sql, params: this.params }; }
}

class FakeDatabase {
  constructor(readonly scenario: Scenario) {}
  prepare(sql: string) { return new FakeStatement(sql, this.scenario); }
  async batch(statements: FakeStatement[]) {
    this.scenario.batchCalls.push(statements.map(item => item.captured));
    if (this.scenario.rateLimitTrigger && statements.some(item => item.captured.sql.includes('INSERT INTO private_message_rate_events'))) {
      throw new Error('PRIVATE_MESSAGE_RATE_LIMITED');
    }
    return statements.map(() => ({ success: true, meta: { changes: 1 } }));
  }
}

function environment(scenario: Partial<Scenario> = {}): Env {
  const state: Scenario = {
    batchCalls: [], runCalls: [], allCalls: [],
    ...scenario,
  };
  return { DB: new FakeDatabase(state) as unknown as D1Database, CHAT: {} as DurableObjectNamespace };
}

function request(body: unknown): Request {
  return new Request('https://tanweer.test/api/v1/chat/private', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
}

async function responseBody(response: Response): Promise<any> {
  return response.json();
}

describe('Phase 5B private chat contract', () => {
  it('canonicalizes participants deterministically and rejects self-conversations', () => {
    expect(canonicalizePrivateParticipantPair('z-user', 'a-user')).toEqual({
      participantAId: 'a-user', participantBId: 'z-user',
    });
    expect(canonicalizePrivateParticipantPair('a-user', 'z-user')).toEqual({
      participantAId: 'a-user', participantBId: 'z-user',
    });
    expect(canonicalizePrivateParticipantPair('a-user', 'a-user')).toBeNull();
    expect(canonicalizePrivateParticipantPair(' ', 'b-user')).toBeNull();
  });

  it('validates private text by Unicode code points and rejects blank/control input', () => {
    expect(validatePrivateMessageText('  Hello 👋  ')).toEqual({ valid: true, text: 'Hello 👋' });
    expect(validatePrivateMessageText('  ')).toMatchObject({ valid: false, code: 'INVALID_MESSAGE' });
    expect(validatePrivateMessageText('hello\u0000world')).toMatchObject({ valid: false, code: 'INVALID_MESSAGE' });
    expect(validatePrivateMessageText('😀'.repeat(4001))).toMatchObject({ valid: false, code: 'MESSAGE_TOO_LONG' });
  });

  it('stores private attachments atomically with a message, receipt, media blob and notification', async () => {
    const env = environment({ sharedGroup: true });
    const form = new FormData();
    form.append('clientNonce', 'nonce-file-12345');
    const png = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x00]);
    form.append('file', new Blob([png], { type: 'image/png' }), 'lesson.png');
    const response = await handleUploadPrivateChatAttachment(
      'private-1', alice, new Request('https://tanweer.test/upload', { method: 'POST', body: form }), env,
    );
    expect(response.status).toBe(201);
    const payload = await responseBody(response);
    expect(payload.message).toMatchObject({
      conversation_id: 'private-1', sender_id: 'user-alice',
      attachment_file_name: 'lesson.png', attachment_mime_type: 'image/png', attachment_file_size: png.length,
    });
    const batches = (env.DB as unknown as FakeDatabase).scenario.batchCalls;
    expect(batches).toHaveLength(1);
    expect(batches[0]).toHaveLength(8);
    expect(batches[0][2].sql).toContain('INSERT INTO private_messages');
    expect(batches[0][3].sql).toContain('private_message_receipts');
    expect(batches[0][4].sql).toContain('INSERT INTO media_blobs');
    expect(batches[0][5].sql).toContain('INSERT INTO private_chat_attachments');
    expect(batches[0][7].sql).toContain('INSERT INTO user_notifications');
    expect(batches[0][4].params[5]).toBe('user-alice');
  });

  it('rejects private attachments for non-participants before writing data', async () => {
    const env = environment({ member: false, sharedGroup: true });
    const form = new FormData();
    form.append('clientNonce', 'nonce-file-12345');
    form.append('file', new Blob([new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d])], { type: 'application/pdf' }), 'private.pdf');
    const response = await handleUploadPrivateChatAttachment(
      'private-1', alice, new Request('https://tanweer.test/upload', { method: 'POST', body: form }), env,
    );
    expect(response.status).toBe(404);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('rejects oversized multipart request bodies before parsing without Content-Length', async () => {
    const env = environment({ member: true, sharedGroup: true });
    const response = await handleUploadPrivateChatAttachment(
      'private-1',
      alice,
      new Request('https://tanweer.test/upload', {
        method: 'POST',
        headers: { 'Content-Type': 'multipart/form-data; boundary=bounded-test' },
        body: new Uint8Array(1_900_000),
      }),
      env,
    );
    expect(response.status).toBe(413);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('rejects private attachment MIME spoofing based on file signatures', async () => {
    const env = environment({ sharedGroup: true });
    const form = new FormData();
    form.append('clientNonce', 'nonce-file-12345');
    form.append('file', new Blob([new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d])], { type: 'image/jpeg' }), 'spoof.jpg');
    const response = await handleUploadPrivateChatAttachment(
      'private-1', alice, new Request('https://tanweer.test/upload', { method: 'POST', body: form }), env,
    );
    expect(response.status).toBe(415);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('streams a private attachment only after the participant-scoped lookup succeeds', async () => {
    const bytes = new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d]);
    const env = environment({
      privateAttachment: { file_name: 'private.pdf', mime_type: 'application/pdf', file_size: bytes.length, data: bytes },
    });
    const response = await handleGetPrivateChatAttachment('attachment-1', alice, env);
    expect(response.status).toBe(200);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(response.headers.get('X-Content-Type-Options')).toBe('nosniff');
    expect(response.headers.get('Content-Disposition')).toContain('private.pdf');
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(bytes);
  });

  it('lets the original sender delete their private attachment and tombstones the message atomically', async () => {
    const env = environment({
      attachmentOwner: {
        id: 'attachment-1',
        message_id: 'message-1',
        media_id: 'media-1',
        conversation_id: 'private-1',
      },
    });
    const response = await handleDeletePrivateChatAttachment('attachment-1', alice, env);
    expect(response.status).toBe(200);
    await expect(response.json()).resolves.toMatchObject({
      success: true, deleted: true, messageId: 'message-1',
    });
    const batch = (env.DB as unknown as FakeDatabase).scenario.batchCalls[0];
    expect(batch).toHaveLength(3);
    expect(batch[0].sql).toContain("UPDATE private_messages");
    expect(batch[0].sql).toContain("deleted_at = ?");
    expect(batch[0].sql).toContain("body = 'Message deleted'");
    expect(batch[0].params).toEqual([expect.any(Number), 'message-1', 'user-alice']);
    expect(batch[1].sql).toContain("DELETE FROM private_chat_attachments");
    expect(batch[1].params).toEqual(['attachment-1', 'user-alice', 'message-1']);
    expect(batch[2].sql).toContain("DELETE FROM media_blobs");
    expect(batch[2].params).toEqual(['media-1', 'user-alice']);
  });

  it('does not allow the other participant to delete an attachment they did not upload', async () => {
    const env = environment({ attachmentOwner: null });
    const response = await handleDeletePrivateChatAttachment('attachment-1', {
      ...alice, userId: 'user-bob',
    }, env);
    expect(response.status).toBe(404);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('rejects an invalid private attachment deletion ID before any database access', async () => {
    const env = environment();
    const response = await handleDeletePrivateChatAttachment('   ', alice, env);
    expect(response.status).toBe(422);
    const state = (env.DB as unknown as FakeDatabase).scenario;
    expect(state.batchCalls).toHaveLength(0);
    expect(state.runCalls).toHaveLength(0);
    expect(state.allCalls).toHaveLength(0);
  });

  it('returns not found for private attachment IDs with no participant-visible row', async () => {
    const env = environment({ privateAttachment: null });
    const response = await handleGetPrivateChatAttachment('attachment-unknown', alice, env);
    expect(response.status).toBe(404);
  });

  it('keeps report reasons on the explicit allowlist', () => {
    expect(isPrivateChatReportReason('BULLYING')).toBe(true);
    expect(isPrivateChatReportReason('HARASSMENT')).toBe(true);
    expect(isPrivateChatReportReason('DROP_TABLE')).toBe(false);
    expect(isPrivateChatReportReason(null)).toBe(false);
  });

  it('limits private-chat contacts to active shared groups and omits blocked accounts', async () => {
    const env = environment();
    const response = await handleListPrivateContacts(alice, env);
    expect(response.status).toBe(200);
    const query = (env.DB as unknown as FakeDatabase).scenario.allCalls[0];
    expect(query.sql).toContain("mine.status = 'ACTIVE'");
    expect(query.sql).toContain("other.status = 'ACTIVE'");
    expect(query.sql).toContain('private_user_blocks');
    expect(query.sql).not.toContain('phone_number');
    expect(query.params).toEqual(['user-alice', 'user-alice', 'user-alice', 'user-alice']);
  });

  it('rejects self-conversation creation without touching the database', async () => {
    const env = environment({ sharedGroup: true });
    const response = await handleCreatePrivateConversation(alice, request({ targetUserId: alice.userId }), env);
    expect(response.status).toBe(422);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('requires a shared active group before creating a private conversation', async () => {
    const env = environment({ sharedGroup: false, existingConversation: false });
    const response = await handleCreatePrivateConversation(alice, request({ targetUserId: 'user-bob' }), env);
    expect(response.status).toBe(404);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('rejects oversized private-chat JSON bodies before database access', async () => {
    const env = environment({ sharedGroup: true });
    const response = await handleCreatePrivateConversation(alice, request({
      targetUserId: 'user-bob', padding: 'x'.repeat(20_000),
    }), env);
    expect(response.status).toBe(413);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('does not create a conversation when either participant has blocked the other', async () => {
    const env = environment({ sharedGroup: true, existingConversation: false, blocked: true });
    const response = await handleCreatePrivateConversation(alice, request({ targetUserId: 'user-bob' }), env);
    expect(response.status).toBe(403);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('creates canonical conversation and both private settings rows in one D1 batch', async () => {
    const env = environment({ sharedGroup: true, existingConversation: false, blocked: false });
    const response = await handleCreatePrivateConversation(alice, request({ targetUserId: 'user-bob' }), env);
    expect(response.status).toBe(201);
    const state = (env.DB as unknown as FakeDatabase).scenario;
    expect(state.batchCalls).toHaveLength(1);
    expect(state.batchCalls[0]).toHaveLength(3);
    expect(state.batchCalls[0][0].params.slice(1, 3)).toEqual(['user-alice', 'user-bob']);
    expect(state.batchCalls[0][1].params[1]).toBe('user-alice');
    expect(state.batchCalls[0][2].params[1]).toBe('user-bob');
  });

  it('returns not-found for a non-participant before querying private message history', async () => {
    const env = environment({ member: false });
    const response = await handleGetPrivateMessages('private-1', alice, env);
    expect(response.status).toBe(404);
    expect((env.DB as unknown as FakeDatabase).scenario.allCalls).toHaveLength(0);
  });

  it('creates a message, recipient receipt and conversation timestamp atomically', async () => {
    const env = environment({ member: true, sharedGroup: true, blocked: false, count: 0, idempotentMessage: null });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(201);
    const batches = (env.DB as unknown as FakeDatabase).scenario.batchCalls;
    expect(batches).toHaveLength(1);
    expect(batches[0]).toHaveLength(6);
    expect(batches[0][0].sql).toContain('DELETE FROM private_message_rate_events');
    expect(batches[0][1].sql).toContain('INSERT INTO private_message_rate_events');
    expect(batches[0][2].sql).toContain('INSERT INTO private_messages');
    expect(batches[0][3].sql).toContain('INSERT INTO private_message_receipts');
    expect(batches[0][3].params[1]).toBe('user-bob');
    expect(batches[0][4].sql).toContain('UPDATE private_conversations');
    expect(batches[0][5].sql).toContain('INSERT INTO user_notifications');
    expect(batches[0][5].sql).toContain('notifications_enabled = 1');
    expect(batches[0][5].sql).toContain('muted_until IS NULL');
    expect(batches[0][5].params[1]).toBe('user-bob');
    expect(batches[0][5].params[2]).toBe('private-1');
  });

  it('suppresses private-message notifications when recipient quiet hours are active', async () => {
    const env = environment({
      member: true,
      sharedGroup: true,
      globalChatSettings: {
        notifications_enabled: 1,
        quiet_hours_enabled: 1,
        quiet_hours_start_minute: 0,
        quiet_hours_end_minute: 1439,
        time_zone: 'UTC',
      },
    });
    const response = await handleSendPrivateMessage(
      'private-1', alice, request({ text: 'Quiet-time message', clientNonce: 'quiet-hours-123' }), env,
    );
    expect(response.status).toBe(201);
    const batch = (env.DB as unknown as FakeDatabase).scenario.batchCalls[0];
    expect(batch[5].sql).toContain('AND ? = 1');
    expect(batch[5].params.at(-1)).toBe(0);
  });

  it('returns 429 when the atomic D1 rate-limit trigger rejects a concurrent reservation', async () => {
    const env = environment({ member: true, sharedGroup: true, blocked: false, count: 29, rateLimitTrigger: true });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(429);
    expect((await responseBody(response)).error.code).toBe('PRIVATE_MESSAGE_RATE_LIMITED');
  });

  it('returns the existing message for an idempotent retry with identical text', async () => {
    const env = environment({
      member: true,
      idempotentMessage: { id: 'message-old', body: 'Hello', created_at: 10 },
    });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(200);
    expect((await responseBody(response)).duplicate).toBe(true);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('rejects reuse of a client nonce with different message content', async () => {
    const env = environment({
      member: true,
      idempotentMessage: { id: 'message-old', body: 'Different body', created_at: 10 },
    });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(409);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('prevents sending when the peer has blocked the current user', async () => {
    const env = environment({ member: true, sharedGroup: true, blocked: true });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(403);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('derives the same private conversation ID for both participant orderings', async () => {
    const forward = await stablePrivateConversationId('user-alice', 'user-bob');
    const reverse = await stablePrivateConversationId('user-bob', 'user-alice');
    expect(forward).toBe(reverse);
    expect(forward).toMatch(/^pc_[a-f0-9]{32}$/);
  });

  it('requires a shared active group before sending a new private message', async () => {
    const env = environment({ member: true, sharedGroup: false, blocked: false, count: 0 });
    const response = await handleSendPrivateMessage('private-1', alice, request({
      text: 'Hello', clientNonce: 'nonce-12345',
    }), env);
    expect(response.status).toBe(403);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('allows only the message recipient to acknowledge delivery', async () => {
    const env = environment({
      deliveryMessage: { id: 'message-1', sender_id: 'user-bob' },
      deliveredAt: null,
    });
    const response = await handleMarkPrivateMessageDelivered('message-1', alice, env);
    expect(response.status).toBe(200);
    const update = (env.DB as unknown as FakeDatabase).scenario.runCalls[0];
    expect(update.sql).toContain('UPDATE private_message_receipts SET delivered_at');
    expect(update.params[2]).toBe('user-alice');
  });

  it('rejects delivery acknowledgements from the original sender', async () => {
    const env = environment({ deliveryMessage: { id: 'message-1', sender_id: 'user-alice' } });
    const response = await handleMarkPrivateMessageDelivered('message-1', alice, env);
    expect(response.status).toBe(422);
    expect((env.DB as unknown as FakeDatabase).scenario.runCalls).toHaveLength(0);
  });

  it('marks read receipts only for the authenticated recipient account', async () => {
    const env = environment({ member: true });
    const response = await handleMarkPrivateConversationRead('private-1', alice, env);
    expect(response.status).toBe(200);
    const batch = (env.DB as unknown as FakeDatabase).scenario.batchCalls[0];
    expect(batch[0].sql).toContain('private_message_receipts');
    expect(batch[0].params[2]).toBe('user-alice');
    expect(batch[1].params[3]).toBe('user-alice');
    expect(batch).toHaveLength(3);
    expect(batch[2].sql).toContain('UPDATE user_notifications');
    expect(batch[2].params).toEqual(expect.arrayContaining(['user-alice', 'private-1']));
  });

  it('searches only the authenticated participant conversations with escaped bounded terms', async () => {
    const env = environment({ member: true });
    const response = await handleSearchPrivateMessages(
      alice,
      new Request('https://tanweer.test/api/v1/chat/private/search?q=math%25_%5C'),
      env
    );
    expect(response.status).toBe(200);
    const query = (env.DB as unknown as FakeDatabase).scenario.allCalls[0];
    expect(query.sql).toContain('c.participant_a_id = ? OR c.participant_b_id = ?');
    expect(query.sql).toContain('m.deleted_at IS NULL');
    expect(query.sql).toContain('a.id IS NULL');
    expect(query.params.slice(0, 3)).toEqual(['user-alice', 'user-alice', 'user-alice']);
    expect(query.params[3]).toBe('%math\\%\\_\\\\%');
    expect(query.params.at(-1)).toBe(50);
  });

  it('rejects private search terms outside the bounded length before querying', async () => {
    const env = environment();
    const response = await handleSearchPrivateMessages(
      alice, new Request('https://tanweer.test/api/v1/chat/private/search?q=x'), env
    );
    expect(response.status).toBe(422);
    expect((env.DB as unknown as FakeDatabase).scenario.allCalls).toHaveLength(0);
  });

  it('marks incoming private receipts unread atomically for the current participant', async () => {
    const env = environment({ member: true });
    const response = await handleMarkPrivateConversationUnread('private-1', alice, env);
    expect(response.status).toBe(200);
    const batch = (env.DB as unknown as FakeDatabase).scenario.batchCalls[0];
    expect(batch).toHaveLength(3);
    expect(batch[0].sql).toContain('UPDATE private_message_receipts SET read_at = NULL');
    expect(batch[0].sql).toContain('sender_id <> ?');
    expect(batch[0].params).toEqual(['user-alice', 'private-1', 'user-alice']);
    expect(batch[2].sql).toContain('UPDATE user_notifications SET read_at = NULL');
    expect(batch[2].params).toEqual(['user-alice', 'private-1']);
  });

  it('does not let non-participants mark a private conversation unread', async () => {
    const env = environment({ member: false });
    const response = await handleMarkPrivateConversationUnread('private-1', alice, env);
    expect(response.status).toBe(404);
    expect((env.DB as unknown as FakeDatabase).scenario.batchCalls).toHaveLength(0);
  });

  it('does not allow a participant to report their own private message', async () => {
    const env = environment({
      member: true,
      reportMessage: { id: 'message-1', conversation_id: 'private-1', sender_id: 'user-alice' },
    });
    const response = await handleReportPrivateMessage('message-1', alice, request({ reasonCode: 'SPAM' }), env);
    expect(response.status).toBe(422);
    expect((env.DB as unknown as FakeDatabase).scenario.runCalls).toHaveLength(0);
  });

  it('creates a report only for another participant message and supports one-report deduplication', async () => {
    const env = environment({
      member: true,
      reportMessage: { id: 'message-1', conversation_id: 'private-1', sender_id: 'user-bob' },
    });
    const response = await handleReportPrivateMessage('message-1', alice, request({
      reasonCode: 'BULLYING', details: 'Repeated harassment in the chat.',
    }), env);
    expect(response.status).toBe(201);
    const inserted = (env.DB as unknown as FakeDatabase).scenario.runCalls[0];
    expect(inserted.sql).toContain('INSERT OR IGNORE INTO private_message_reports');
    expect(inserted.params[3]).toBe('user-alice');
    expect(inserted.params[4]).toBe('BULLYING');
  });
  it('clears a participant mute only when the explicit clearMute flag is true', async () => {
    const env = environment({
      settings: { muted_until: Date.now() + 60_000, archived_at: null, last_read_at: 0, notifications_enabled: 1 },
    });
    const response = await handleUpdatePrivateConversationSettings('private-1', alice, request({ clearMute: true }), env);
    expect(response.status).toBe(200);
    expect((await responseBody(response)).settings.mutedUntil).toBeNull();
    const update = (env.DB as unknown as FakeDatabase).scenario.runCalls.find(call => call.sql.includes('UPDATE private_conversation_settings'));
    expect(update?.params[0]).toBeNull();
  });

  it('rejects a mute request that tries to clear and set the mute timestamp together', async () => {
    const env = environment();
    const response = await handleUpdatePrivateConversationSettings(
      'private-1', alice, request({ clearMute: true, mutedUntil: Date.now() + 60_000 }), env,
    );
    expect(response.status).toBe(422);
    expect((env.DB as unknown as FakeDatabase).scenario.runCalls).toHaveLength(0);
  });

});
