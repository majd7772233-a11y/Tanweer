import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  detectGroupChatAttachmentMime,
  handleGetGroupChatAttachment,
  handleUploadGroupChatAttachment,
  sanitizeGroupChatAttachmentName,
} from '../src/services/groupChatAttachments';

const PNG_BYTES = new Uint8Array([
  0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
  0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
]);

function makeUser(userId = 'member-1'): UserContext {
  return {
    userId,
    phoneNumber: '777000001',
    fullName: 'عضو اختبار',
    gradeId: 10,
    sectionId: 'A',
    role: 'STUDENT',
  };
}

class GroupAttachmentDb {
  activeMember = true;
  chatPolicy = 'MEMBERS';
  uploaded: {
    id: string; timestamp: number; attachment_id: string; file_name: string;
    mime_type: string; file_size: number; checksum: string; client_nonce: string;
    data: Uint8Array; group_id: string; uploader_id: string;
  } | null = null;
  batches: Array<Array<{ sql: string; params: unknown[] }>> = [];
  private lastStatements: Array<{ sql: string; params: unknown[] }> = [];

  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const statement = {
      sql,
      get params() { return params; },
      bind(...values: unknown[]) { params = values; return statement; },
      async first<T = unknown>(): Promise<T | null> {
        const normalized = sql.replace(/\s+/g, ' ');
        if (normalized.includes('FROM group_members WHERE group_id = ?')) {
          return db.activeMember ? ({ role: 'STUDENT', status: 'ACTIVE' } as T) : null;
        }
        if (normalized.includes('SELECT g.chat_policy, gm.role AS member_role')) {
          return db.activeMember ? ({ chat_policy: db.chatPolicy, member_role: 'STUDENT', global_role: 'STUDENT' } as T) : null;
        }
        if (normalized.includes('FROM chat_messages m') && normalized.includes('client_nonce = ?')) {
          const row = db.uploaded;
          if (!row || row.group_id !== params[0] || row.uploader_id !== params[1] || row.client_nonce !== params[2]) return null;
          return {
            id: row.id, timestamp: row.timestamp, attachment_id: row.attachment_id,
            file_name: row.file_name, mime_type: row.mime_type,
            file_size: row.file_size, checksum: row.checksum,
          } as T;
        }
        if (normalized.includes('FROM group_chat_attachments a')) {
          const row = db.uploaded;
          if (!row || row.attachment_id !== params[0] || row.group_id !== params[1] || !db.activeMember) return null;
          return {
            file_name: row.file_name, mime_type: row.mime_type,
            file_size: row.file_size, data: row.data,
          } as T;
        }
        return null;
      },
      async all<T = unknown>() { return { results: [] as T[] }; },
      async run() { return { success: true, meta: { changes: 1 } }; },
    };
    return statement;
  }

  async batch(statements: Array<{ sql: string; params: unknown[] }>) {
    this.lastStatements = statements.map(statement => ({ sql: statement.sql, params: statement.params }));
    this.batches.push(this.lastStatements);
    const message = this.lastStatements.find(item => item.sql.includes('INSERT INTO chat_messages'));
    const media = this.lastStatements.find(item => item.sql.includes('INSERT INTO media_blobs'));
    const attachment = this.lastStatements.find(item => item.sql.includes('INSERT INTO group_chat_attachments'));
    if (message && media && attachment) {
      this.uploaded = {
        id: String(message.params[0]), group_id: String(message.params[1]),
        uploader_id: String(message.params[2]), timestamp: Number(message.params[5]),
        client_nonce: String(message.params[6]), attachment_id: String(attachment.params[0]),
        file_name: String(attachment.params[5]), mime_type: String(attachment.params[6]),
        file_size: Number(attachment.params[7]), checksum: String(attachment.params[8]),
        data: media.params[2] as Uint8Array,
      };
    }
    return statements.map(() => ({ success: true, meta: { changes: 1 } }));
  }
}

function makeEnv(db: GroupAttachmentDb): Env {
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

function makeUploadRequest(bytes: Uint8Array, clientNonce = 'nonce-group-0001') {
  const form = new FormData();
  form.set('file', new Blob([bytes], { type: 'image/png' }), 'صورة.png');
  form.set('clientNonce', clientNonce);
  return new Request('https://tanweer.test/api/v1/groups/group-1/attachments', {
    method: 'POST', body: form,
  });
}

describe('phase 6.1 group chat attachments', () => {
  it('detects supported binary signatures and rejects MIME spoofing', () => {
    expect(detectGroupChatAttachmentMime(PNG_BYTES)).toBe('image/png');
    expect(detectGroupChatAttachmentMime(new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d, 0x31]))).toBe('application/pdf');
    expect(detectGroupChatAttachmentMime(new Uint8Array([0xff, 0xd8, 0xff, 0x00]))).toBe('image/jpeg');
    expect(detectGroupChatAttachmentMime(new Uint8Array([0x00, 0x00, 0x00, 0x00]))).toBeNull();
  });

  it('removes path separators and control characters from attachment names', () => {
    expect(sanitizeGroupChatAttachmentName('../../folder/\u0000photo.png')).toBe('.._.._folder__photo.png');
    expect(sanitizeGroupChatAttachmentName('')).toBe('attachment');
  });

  it('rejects non-members before accepting any upload bytes', async () => {
    const db = new GroupAttachmentDb();
    db.activeMember = false;
    const response = await handleUploadGroupChatAttachment(
      'group-1', makeUser(), makeUploadRequest(PNG_BYTES), makeEnv(db),
    );
    expect(response.status).toBe(403);
    expect(db.batches).toHaveLength(0);
  });

  it('persists message, recipient snapshot, blob and metadata atomically, then deduplicates exact retries', async () => {
    const db = new GroupAttachmentDb();
    const env = makeEnv(db);
    const first = await handleUploadGroupChatAttachment(
      'group-1', makeUser(), makeUploadRequest(PNG_BYTES), env,
    );
    const firstBody = await first.json() as any;
    expect(first.status).toBe(201);
    expect(firstBody.success).toBe(true);
    expect(firstBody.message.attachmentMimeType).toBe('image/png');
    expect(firstBody.message.attachmentFileSize).toBe(PNG_BYTES.byteLength);
    expect(db.batches).toHaveLength(1);
    expect(db.batches[0]).toHaveLength(5);

    const retry = await handleUploadGroupChatAttachment(
      'group-1', makeUser(), makeUploadRequest(PNG_BYTES), env,
    );
    const retryBody = await retry.json() as any;
    expect(retry.status).toBe(200);
    expect(retryBody.duplicate).toBe(true);
    expect(retryBody.message.id).toBe(firstBody.message.id);
    expect(db.batches).toHaveLength(1);
  });

  it('rejects reuse of an idempotency nonce for different file bytes', async () => {
    const db = new GroupAttachmentDb();
    const env = makeEnv(db);
    await handleUploadGroupChatAttachment('group-1', makeUser(), makeUploadRequest(PNG_BYTES), env);
    const changed = new Uint8Array([...PNG_BYTES, 0x01]);
    const response = await handleUploadGroupChatAttachment(
      'group-1', makeUser(), makeUploadRequest(changed), env,
    );
    expect(response.status).toBe(409);
    expect((await response.json() as any).error.code).toBe('GROUP_ATTACHMENT_IDEMPOTENCY_CONFLICT');
    expect(db.batches).toHaveLength(1);
  });

  it('serves downloads only to active group members and never as publicly cacheable media', async () => {
    const db = new GroupAttachmentDb();
    await handleUploadGroupChatAttachment('group-1', makeUser(), makeUploadRequest(PNG_BYTES), makeEnv(db));
    const attachmentId = db.uploaded!.attachment_id;
    const env = makeEnv(db);

    db.activeMember = false;
    const forbidden = await handleGetGroupChatAttachment('group-1', attachmentId, makeUser(), env);
    expect(forbidden.status).toBe(403);

    db.activeMember = true;
    const allowed = await handleGetGroupChatAttachment('group-1', attachmentId, makeUser(), env);
    expect(allowed.status).toBe(200);
    expect(allowed.headers.get('Cache-Control')).toBe('private, no-store');
    expect(allowed.headers.get('X-Content-Type-Options')).toBe('nosniff');
    expect(allowed.headers.get('Content-Type')).toBe('image/png');
    expect(new Uint8Array(await allowed.arrayBuffer())).toEqual(PNG_BYTES);
  });
});
