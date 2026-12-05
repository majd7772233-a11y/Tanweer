import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { mapChatMessage } from '../lib/mappers';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { Permission, hasPermission } from '../lib/permissions';
import { Role, normalizeRole } from '../lib/roles';
import { isValidIanaTimeZone } from '../lib/chatPreferences';

export const MAX_CHAT_MESSAGE_CHARACTERS = 2000;
export const MAX_CHAT_BODY_BYTES = 16 * 1024;
export const MAX_CHAT_FRAME_BYTES = 16 * 1024;
export const CHAT_RATE_LIMIT_WINDOW_MS = 60_000;
export const CHAT_RATE_LIMIT_BURST_WINDOW_MS = 10_000;
export const CHAT_RATE_LIMIT_MAX_PER_WINDOW = 30;
export const CHAT_RATE_LIMIT_MAX_BURST = 8;
export const CHAT_MESSAGE_EDIT_WINDOW_MS = 15 * 60_000;
export const CHAT_REACTION_EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🙏', '🔥', '✅'] as const;

export type ChatMessageValidation =
  | { valid: true; text: string }
  | { valid: false; code: 'INVALID_INPUT' | 'MESSAGE_TOO_LONG'; message: string };

export interface ChatRateLimitStorage {
  get<T = unknown>(key: string): Promise<T | undefined>;
  put<T = unknown>(key: string, value: T): Promise<void>;
}

export type ChatRequestBodyReadResult =
  | { ok: true; text: string }
  | { ok: false; reason: 'TOO_LARGE' | 'UNREADABLE' };

export async function readChatRequestBody(body: ReadableStream<Uint8Array> | null): Promise<ChatRequestBodyReadResult> {
  if (!body) return { ok: true, text: '' };
  const reader = body.getReader();
  const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: false });
  let totalBytes = 0;
  let text = '';
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      totalBytes += chunk.value.byteLength;
      if (totalBytes > MAX_CHAT_BODY_BYTES) {
        try { await reader.cancel('Request body exceeds the chat payload limit'); } catch {}
        return { ok: false, reason: 'TOO_LARGE' };
      }
      text += decoder.decode(chunk.value, { stream: true });
    }
    text += decoder.decode();
    return { ok: true, text };
  } catch {
    try { await reader.cancel(); } catch {}
    return { ok: false, reason: 'UNREADABLE' };
  } finally {
    try { reader.releaseLock(); } catch {}
  }
}

export function getChatFrameByteLength(data: unknown): number {
  if (typeof data === 'string') return new TextEncoder().encode(data).byteLength;
  if (data instanceof ArrayBuffer) return data.byteLength;
  if (ArrayBuffer.isView(data)) return data.byteLength;
  return Number.POSITIVE_INFINITY;
}

export function validateChatMessageText(value: unknown): ChatMessageValidation {
  if (typeof value !== 'string' || !value.trim()) {
    return { valid: false, code: 'INVALID_INPUT', message: 'يرجى كتابة نص الرسالة' };
  }
  const text = value.trim();
  if (Array.from(text).length > MAX_CHAT_MESSAGE_CHARACTERS) {
    return { valid: false, code: 'MESSAGE_TOO_LONG', message: 'الحد الأقصى لطول الرسالة هو ' + MAX_CHAT_MESSAGE_CHARACTERS + ' حرفاً.' };
  }
  return { valid: true, text };
}

export async function consumeChatRateLimit(storage: ChatRateLimitStorage, userId: string, now = Date.now()): Promise<boolean> {
  if (!userId.trim()) return false;
  const key = 'chat_rate_limit:' + userId;
  const stored = await storage.get<unknown>(key);
  const recent = Array.isArray(stored)
    ? stored.filter((t): t is number => typeof t === 'number' && Number.isFinite(t) && t <= now && t > now - CHAT_RATE_LIMIT_WINDOW_MS)
    : [];
  const burstCount = recent.filter(t => t > now - CHAT_RATE_LIMIT_BURST_WINDOW_MS).length;
  if (recent.length >= CHAT_RATE_LIMIT_MAX_PER_WINDOW || burstCount >= CHAT_RATE_LIMIT_MAX_BURST) return false;
  recent.push(now);
  await storage.put(key, recent);
  return true;
}

export interface PersistedChatMessageIdentity {
  group_id: string;
  sender_id: string;
  text: string;
  timestamp: number;
  reply_to_message_id?: string | null;
  mention_user_ids_json?: string | null;
  topic_id?: string | null;
}

export function isSamePersistedChatMessage(
  existing: PersistedChatMessageIdentity | null,
  expected: { groupId: string; senderId: string; text: string; replyToMessageId?: string | null; mentionUserIdsJson?: string; topicId?: string | null }
): existing is PersistedChatMessageIdentity {
  return !!existing &&
    existing.group_id === expected.groupId &&
    existing.sender_id === expected.senderId &&
    existing.text === expected.text &&
    (existing.reply_to_message_id ?? null) === (expected.replyToMessageId ?? null) &&
    (existing.mention_user_ids_json ?? '[]') === (expected.mentionUserIdsJson ?? '[]') &&
    (existing.topic_id ?? null) === (expected.topicId ?? null);
}

export interface ChatReceiptStats {
  recipientCount: number;
  deliveredCount: number;
  readCount: number;
  readReceiptEligibleCount: number;
  status: 'SENT_TO_SERVER' | 'DELIVERED_TO_ALL' | 'READ_BY_ALL';
}

export function resolveChatDeliveryStatus(stats: {
  recipientCount: number;
  deliveredCount: number;
  readCount: number;
  readReceiptEligibleCount: number;
}): ChatReceiptStats['status'] {
  if (stats.recipientCount <= 0 || stats.deliveredCount < stats.recipientCount) return 'SENT_TO_SERVER';
  if (stats.readReceiptEligibleCount > 0 && stats.readCount >= stats.readReceiptEligibleCount) return 'READ_BY_ALL';
  return 'DELIVERED_TO_ALL';
}

export interface ChatRecipientDeviceReceipt {
  user_id: string;
  delivered_at: number | null;
  read_at: number | null;
  read_receipts_enabled: number;
  user_read_receipts_enabled: number;
}

/** Aggregate installation receipts once per recipient account, not once per device. */
export function aggregateChatRecipientDevices(rows: ChatRecipientDeviceReceipt[]): ChatReceiptStats {
  const recipients = new Map<string, { delivered: boolean; read: boolean; readEligible: boolean }>();
  for (const row of rows) {
    if (!row.user_id) continue;
    const readEligible = Number(row.read_receipts_enabled) === 1 && Number(row.user_read_receipts_enabled ?? 1) === 1;
    const recipient = recipients.get(row.user_id) ?? { delivered: false, read: false, readEligible: false };
    recipient.delivered ||= row.delivered_at != null;
    recipient.readEligible ||= readEligible;
    recipient.read ||= readEligible && row.read_at != null;
    recipients.set(row.user_id, recipient);
  }
  const recipientCount = recipients.size;
  const deliveredCount = Array.from(recipients.values()).filter(recipient => recipient.delivered).length;
  const readCount = Array.from(recipients.values()).filter(recipient => recipient.read).length;
  const readReceiptEligibleCount = Array.from(recipients.values()).filter(recipient => recipient.readEligible).length;
  return {
    recipientCount,
    deliveredCount,
    readCount,
    readReceiptEligibleCount,
    status: resolveChatDeliveryStatus({ recipientCount, deliveredCount, readCount, readReceiptEligibleCount }),
  };
}

export async function getMessageReceiptStats(env: Env, messageId: string): Promise<ChatReceiptStats> {
  const rows = await env.DB.prepare(
    `SELECT r.user_id, r.delivered_at, r.read_at,
            r.read_receipts_enabled,
            COALESCE(s.read_receipts_enabled, 1) AS user_read_receipts_enabled
     FROM chat_message_recipients r
     LEFT JOIN chat_user_settings s ON s.user_id = r.user_id
     WHERE r.message_id = ?`
  ).bind(messageId).all<ChatRecipientDeviceReceipt>();
  return aggregateChatRecipientDevices(rows.results || []);
}

export type ChatActionRateLimitResult = 'ALLOWED' | 'LIMITED' | 'UNAVAILABLE';

export async function consumeGroupChatActionRateLimit(
  groupId: string,
  userId: string,
  env: Env
): Promise<ChatActionRateLimitResult> {
  try {
    const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
    const response = await stub.fetch(new Request('http://internal/rate-limit', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ userId }),
    }));
    if (response.status === 429) return 'LIMITED';
    if (!response.ok) return 'UNAVAILABLE';
    const body = await response.json() as { allowed?: boolean };
    return body.allowed === true ? 'ALLOWED' : 'LIMITED';
  } catch {
    return 'UNAVAILABLE';
  }
}

function chatRateLimitError(result: ChatActionRateLimitResult): Response | null {
  if (result === 'ALLOWED') return null;
  if (result === 'LIMITED') {
    return errorResponse('RATE_LIMIT_EXCEEDED', 'أرسلت إجراءات كثيرة خلال وقت قصير. انتظر قليلاً ثم حاول مجدداً.', 429);
  }
  return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إجراءات المحادثة. حاول مجدداً.', 503);
}
export type GroupMentionValidation =
  | { valid: true; userIds: string[] }
  | { valid: false; code: 'INVALID_MENTIONS'; message: string };

/** Resolve every requested @mention against the current active group roster. */
export async function validateGroupChatMentionSelection(
  env: Env,
  groupId: string,
  senderId: string,
  text: string,
  rawUserIds: unknown
): Promise<GroupMentionValidation> {
  if (rawUserIds == null) return { valid: true, userIds: [] };
  if (!Array.isArray(rawUserIds) || rawUserIds.length > 10) {
    return { valid: false, code: 'INVALID_MENTIONS', message: 'You can mention up to ten active group members.' };
  }
  const ids = rawUserIds.map((value) => typeof value === 'string' ? value.trim() : '');
  if (ids.some((id) => !id || id.length > 128) || new Set(ids).size !== ids.length) {
    return { valid: false, code: 'INVALID_MENTIONS', message: 'The mention selection is invalid.' };
  }
  if (ids.length === 0) return { valid: true, userIds: [] };
  const placeholders = ids.map(() => '?').join(', ');
  const roster = await env.DB.prepare(
    `SELECT gm.user_id, u.full_name
     FROM group_members gm JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE' AND gm.user_id IN (${placeholders})`
  ).bind(groupId, ...ids).all<{ user_id: string; full_name: string }>();
  const rows = roster.results ?? [];
  if (rows.length !== ids.length || rows.some((row) => row.user_id === senderId)) {
    return { valid: false, code: 'INVALID_MENTIONS', message: 'Mentions can target active members of this group only.' };
  }
  const normalizedText = text.toLocaleLowerCase();
  for (const row of rows) {
    const displayToken = '@' + String(row.full_name ?? '').trim();
    if (displayToken.length <= 1 || !normalizedText.includes(displayToken.toLocaleLowerCase())) {
      return { valid: false, code: 'INVALID_MENTIONS', message: 'The message must contain the selected member display name.' };
    }
  }
  return { valid: true, userIds: rows.map((row) => String(row.user_id)) };
}

export interface PersistGroupChatMessageInput {
  id: string;
  groupId: string;
  senderId: string;
  senderName: string;
  senderGradeSection: string;
  text: string;
  timestamp: number;
  replyToMessageId: string | null;
  mentionUserIds?: string[];
  topicId?: string | null;
}

export interface PersistGroupChatMessageResult {
  conflict: boolean;
  wasInserted: boolean;
  timestamp: number;
  receiptStats: ChatReceiptStats;
}

/**
 * Persist a chat message and freeze its recipient-device snapshot in one D1 batch.
 * Pre-5A history receives a populated marker during migration, so replaying old
 * offline messages never adds members who joined after those messages were sent.
 */
export async function persistGroupChatMessageAndSnapshot(
  env: Env,
  input: PersistGroupChatMessageInput
): Promise<PersistGroupChatMessageResult> {
  const canonicalMentionUserIds = [...new Set(input.mentionUserIds ?? [])].sort();
  const mentionUserIdsJson = JSON.stringify(canonicalMentionUserIds);
  const mentionStatements = canonicalMentionUserIds.flatMap((mentionedUserId) => {
    const notificationId = generateId('notice');
    return [
      env.DB.prepare(
        `INSERT OR IGNORE INTO group_chat_mentions
           (message_id, group_id, mentioned_user_id, sender_id, created_at)
         SELECT ?, ?, gm.user_id, ?, ?
         FROM group_members gm
         WHERE gm.group_id = ? AND gm.user_id = ? AND gm.status = 'ACTIVE'
           AND gm.user_id != ?
           AND EXISTS (
             SELECT 1 FROM chat_messages persisted
             WHERE persisted.id = ? AND persisted.group_id = ? AND persisted.sender_id = ?
               AND persisted.text = ? AND persisted.reply_to_message_id IS ?
               AND persisted.topic_id IS ? AND persisted.recipients_snapshotted_at IS NOT NULL
               AND EXISTS (SELECT 1 FROM json_each(persisted.mention_user_ids_json) selected WHERE selected.value = gm.user_id)
           )`
      ).bind(input.id, input.groupId, input.senderId, input.timestamp, input.groupId, mentionedUserId, input.senderId, input.id, input.groupId, input.senderId, input.text, input.replyToMessageId, input.topicId ?? null),
      env.DB.prepare(
        `INSERT OR IGNORE INTO user_notifications
           (id, user_id, type, title, body, encrypted_payload, group_id, related_id, created_at)
         SELECT ?, m.mentioned_user_id, 'GROUP_CHAT_MENTION', 'تمت الإشارة إليك في محادثة',
                'ذكرك ' || COALESCE(sender.full_name, 'أحد الأعضاء') || ' في رسالة داخل المجموعة.',
                NULL, m.group_id, m.message_id, ?
         FROM group_chat_mentions m
         JOIN users sender ON sender.id = m.sender_id
         LEFT JOIN chat_user_settings s ON s.user_id = m.mentioned_user_id
         WHERE m.message_id = ? AND m.group_id = ? AND m.mentioned_user_id = ?
           AND COALESCE(s.notifications_enabled, 1) = 1`
      ).bind(notificationId, input.timestamp, input.id, input.groupId, mentionedUserId),
    ];
  });
  const messageInsert = input.topicId
    ? env.DB.prepare(
        `INSERT OR IGNORE INTO chat_messages
           (id, group_id, sender_id, sender_name, sender_grade_section, text, timestamp, reply_to_message_id, message_type, mention_user_ids_json, topic_id)
         SELECT ?, ?, ?, ?, ?, ?, ?, ?, 'USER', ?, ?
         WHERE EXISTS (SELECT 1 FROM group_chat_topics t
                       WHERE t.id = ? AND t.group_id = ? AND t.closed_at IS NULL)`
      ).bind(
        input.id, input.groupId, input.senderId, input.senderName,
        input.senderGradeSection, input.text, input.timestamp, input.replyToMessageId,
        mentionUserIdsJson, input.topicId, input.topicId, input.groupId
      )
    : env.DB.prepare(
        `INSERT OR IGNORE INTO chat_messages
           (id, group_id, sender_id, sender_name, sender_grade_section, text, timestamp, reply_to_message_id, message_type, mention_user_ids_json, topic_id)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'USER', ?, NULL)`
      ).bind(
        input.id, input.groupId, input.senderId, input.senderName,
        input.senderGradeSection, input.text, input.timestamp, input.replyToMessageId, mentionUserIdsJson
      );
  const statements = [
    messageInsert,
    env.DB.prepare(
      `INSERT OR IGNORE INTO chat_message_recipients
         (message_id, user_id, device_id, read_receipts_enabled)
       SELECT ?, gm.user_id, COALESCE(d.device_id, 'account:' || gm.user_id),
              COALESCE(s.read_receipts_enabled, 1)
       FROM group_members gm
       LEFT JOIN devices d ON d.user_id = gm.user_id
         AND EXISTS (
           SELECT 1 FROM sessions active_session
           WHERE active_session.user_id = d.user_id
             AND active_session.device_id = d.device_id
             AND active_session.expires_at > ?
         )
       LEFT JOIN chat_user_settings s ON s.user_id = gm.user_id
       WHERE gm.group_id = ? AND gm.status = 'ACTIVE' AND gm.user_id != ?
         AND EXISTS (
           SELECT 1 FROM chat_messages m
           WHERE m.id = ? AND m.group_id = ? AND m.sender_id = ?
             AND m.text = ? AND m.reply_to_message_id IS ?
             AND m.topic_id IS ? AND m.recipients_snapshotted_at IS NULL
         )`
    ).bind(
      input.id, input.timestamp, input.groupId, input.senderId,
      input.id, input.groupId, input.senderId, input.text, input.replyToMessageId, input.topicId ?? null
    ),
    env.DB.prepare(
      `UPDATE chat_messages SET recipients_snapshotted_at = ?
       WHERE id = ? AND group_id = ? AND sender_id = ? AND text = ?
         AND reply_to_message_id IS ? AND topic_id IS ? AND recipients_snapshotted_at IS NULL`
    ).bind(
      input.timestamp, input.id, input.groupId, input.senderId,
      input.text, input.replyToMessageId, input.topicId ?? null
    ),
    ...(input.topicId ? [env.DB.prepare(
      `UPDATE group_chat_topics SET last_activity_at = MAX(last_activity_at, ?)
       WHERE id = ? AND group_id = ? AND closed_at IS NULL
         AND EXISTS (SELECT 1 FROM chat_messages m WHERE m.id = ? AND m.group_id = ?
                     AND m.topic_id = ? AND m.sender_id = ? AND m.timestamp = ?)`
    ).bind(input.timestamp, input.topicId, input.groupId, input.id, input.groupId, input.topicId, input.senderId, input.timestamp)] : []),
    ...mentionStatements,
  ];
  const results = await env.DB.batch(statements);

  const wasInserted = results[0]?.meta?.changes === 1;
  let persistedTimestamp = input.timestamp;
  if (!wasInserted) {
    const existing = await env.DB.prepare(
      `SELECT group_id, sender_id, text, timestamp, reply_to_message_id, mention_user_ids_json, topic_id
       FROM chat_messages WHERE id = ?`
    ).bind(input.id).first<PersistedChatMessageIdentity>();
    if (!isSamePersistedChatMessage(existing, {
      groupId: input.groupId,
      senderId: input.senderId,
      text: input.text,
      replyToMessageId: input.replyToMessageId,
      mentionUserIdsJson,
      topicId: input.topicId ?? null,
    })) {
      return {
        conflict: true,
        wasInserted: false,
        timestamp: input.timestamp,
        receiptStats: {
          recipientCount: 0,
          deliveredCount: 0,
          readCount: 0,
          readReceiptEligibleCount: 0,
          status: 'SENT_TO_SERVER',
        },
      };
    }
    persistedTimestamp = existing.timestamp;
  }

  return {
    conflict: false,
    wasInserted,
    timestamp: persistedTimestamp,
    receiptStats: await getMessageReceiptStats(env, input.id),
  };
}
export async function getGroupChatSendPermission(
  groupId: string,
  userId: string,
  globalRole: string,
  env: Env
): Promise<{ allowed: boolean; chatPolicy: string; memberRole: string }> {
  const row = await env.DB.prepare(
    `SELECT g.chat_policy, gm.role AS member_role, u.role AS global_role
     FROM groups g
     JOIN group_members gm ON gm.group_id = g.id AND gm.user_id = ? AND gm.status = 'ACTIVE'
     JOIN users u ON u.id = gm.user_id
     WHERE g.id = ?`
  ).bind(userId, groupId).first<{ chat_policy: string | null; member_role: string; global_role: string }>();

  if (!row) return { allowed: false, chatPolicy: 'UNKNOWN', memberRole: Role.STUDENT };
  const chatPolicy = (row.chat_policy || 'MEMBERS').toUpperCase();
  const effectiveGlobalRole = normalizeRole(row.global_role || globalRole);
  const groupRole = normalizeRole(row.member_role || Role.STUDENT);
  if (chatPolicy !== 'STAFF_ONLY') return { allowed: true, chatPolicy, memberRole: groupRole };

  const allowedRoles = new Set<Role>([Role.TEACHER, Role.ADMIN, Role.SYSTEM_OWNER]);
  return {
    allowed: allowedRoles.has(effectiveGlobalRole) || groupRole === Role.TEACHER || groupRole === Role.ADMIN,
    chatPolicy,
    memberRole: groupRole,
  };
}

/** Persist an auditable event and publish it as a timeline item, never as a fake user. */
export async function recordGroupSystemEvent(
  env: Env,
  input: {
    groupId: string;
    eventType: string;
    actorId?: string | null;
    targetUserId?: string | null;
    payload?: Record<string, unknown>;
    createdAt?: number;
  }
): Promise<string | null> {
  const id = generateId('gse');
  const createdAt = input.createdAt ?? Date.now();
  const payloadJson = JSON.stringify(input.payload ?? {});
  if (payloadJson.length > 8 * 1024) return null;
  try {
    await env.DB.prepare(
      `INSERT INTO chat_group_events
       (id, group_id, event_type, actor_id, target_user_id, payload_json, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).bind(id, input.groupId, input.eventType, input.actorId ?? null, input.targetUserId ?? null, payloadJson, createdAt).run();

    try {
      const stub = env.CHAT.get(env.CHAT.idFromName(input.groupId));
      const eventPayload = input.payload ?? {};
      const displayText = typeof eventPayload.displayText === 'string'
        ? eventPayload.displayText
        : input.eventType;
      await stub.fetch(new Request('http://internal/broadcast', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          type: 'system_event',
          id,
          groupId: input.groupId,
          eventType: input.eventType,
          text: displayText,
          payload: eventPayload,
          timestamp: createdAt,
        }),
      }));
    } catch {
      // D1 remains authoritative; reconnect/history reconciliation delivers the event.
    }
    return id;
  } catch {
    // Do not fail a completed membership operation because a secondary timeline event failed.
    return null;
  }
}

/** Mark the authenticated installation's receipt only. The DO injects identity from its session. */
export async function markGroupMessageReceipts(
  env: Env,
  input: {
    groupId: string;
    userId: string;
    deviceId: string;
    messageIds: string[];
    kind: 'DELIVERED' | 'READ';
    now?: number;
  }
): Promise<Array<{ messageId: string; senderId: string } & ChatReceiptStats>> {
  const membership = await env.DB.prepare(
    `SELECT 1 AS active FROM group_members
     WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' LIMIT 1`
  ).bind(input.groupId, input.userId).first<{ active: number }>();
  if (!membership) return [];

  const now = input.now ?? Date.now();
  const deviceId = input.deviceId.trim() || ('account:' + input.userId);
  const ids = Array.from(new Set(input.messageIds)).slice(0, 100);
  const updates: Array<{ messageId: string; senderId: string } & ChatReceiptStats> = [];

  for (const messageId of ids) {
    if (!messageId || messageId.length > 128) continue;
    const targetMessage = await env.DB.prepare(
      `SELECT sender_id FROM chat_messages
       WHERE id = ? AND group_id = ? AND sender_id != ? AND deleted_at IS NULL
       LIMIT 1`
    ).bind(messageId, input.groupId, input.userId).first<{ sender_id: string }>();
    if (!targetMessage) continue;

    if (input.kind === 'READ') {
      await env.DB.prepare(
        `UPDATE chat_message_recipients
         SET delivered_at = COALESCE(delivered_at, ?), read_at = COALESCE(read_at, ?)
         WHERE message_id = ? AND user_id = ?
           AND (device_id = ? OR device_id = 'account:' || user_id)
           AND read_receipts_enabled = 1
           AND COALESCE((SELECT read_receipts_enabled FROM chat_user_settings WHERE user_id = ?), 1) = 1
           AND EXISTS (
             SELECT 1 FROM chat_messages m
             WHERE m.id = chat_message_recipients.message_id
               AND m.group_id = ? AND m.sender_id != ? AND m.deleted_at IS NULL
           )`
      ).bind(now, now, messageId, input.userId, deviceId, input.userId, input.groupId, input.userId).run();
    } else {
      await env.DB.prepare(
        `UPDATE chat_message_recipients
         SET delivered_at = COALESCE(delivered_at, ?)
         WHERE message_id = ? AND user_id = ?
           AND (device_id = ? OR device_id = 'account:' || user_id)
           AND EXISTS (
             SELECT 1 FROM chat_messages m
             WHERE m.id = chat_message_recipients.message_id
               AND m.group_id = ? AND m.sender_id != ? AND m.deleted_at IS NULL
           )`
      ).bind(now, messageId, input.userId, deviceId, input.groupId, input.userId).run();
    }
    updates.push({ messageId, senderId: targetMessage.sender_id, ...(await getMessageReceiptStats(env, messageId)) });
  }
  return updates;
}

export async function handleGetGroupMessages(groupId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;

  const result = await env.DB.prepare(
    `WITH timeline AS (
       SELECT m.id, m.group_id, m.sender_id, m.sender_name, m.sender_grade_section, m.text,
              m.timestamp, m.reply_to_message_id, m.message_type, m.topic_id, m.edited_at, m.deleted_at,
              NULL AS system_event_type, NULL AS system_event_payload,
              a.id AS attachment_id, a.file_name AS attachment_file_name,
              a.mime_type AS attachment_mime_type, a.file_size AS attachment_file_size,
              p.id AS poll_id
       FROM chat_messages m
       LEFT JOIN group_chat_attachments a ON a.message_id = m.id AND a.group_id = m.group_id
       LEFT JOIN group_chat_polls p ON p.message_id = m.id AND p.group_id = m.group_id
       WHERE m.group_id = ? AND m.topic_id IS NULL
       UNION ALL
       SELECT e.id, e.group_id, NULL AS sender_id, NULL AS sender_name,
              NULL AS sender_grade_section, NULL AS text, e.created_at AS timestamp,
              NULL AS reply_to_message_id, 'SYSTEM' AS message_type, NULL AS edited_at,
              NULL AS deleted_at, e.event_type AS system_event_type,
              e.payload_json AS system_event_payload,
              NULL AS attachment_id, NULL AS attachment_file_name,
              NULL AS attachment_mime_type, NULL AS attachment_file_size, NULL AS poll_id
       FROM chat_group_events e WHERE e.group_id = ?
     ),
     recent AS (
       SELECT * FROM timeline ORDER BY timestamp DESC, id DESC LIMIT 100
     )
     SELECT * FROM recent ORDER BY timestamp ASC, id ASC`
  ).bind(groupId, groupId).all<any>();

  const rows = result.results || [];
  const receiptByMessage = new Map<string, ChatReceiptStats>();
  const reactionsByMessage = new Map<string, Array<{ emoji: string; count: number; reactedByMe: boolean }>>();
  const pinnedMessageIds = new Set<string>();
  const timelineMessageIds = Array.from(new Set(
    rows.filter(row => row.message_type !== 'SYSTEM').map(row => String(row.id))
  ));
  if (timelineMessageIds.length > 0) {
    const messagePlaceholders = timelineMessageIds.map(() => '?').join(', ');
    // Receipts are only shown for the current user's messages, not every message ever sent.
    const receiptRows = await env.DB.prepare(
      `SELECT m.id AS message_id, r.user_id, r.delivered_at, r.read_at,
              COALESCE(r.read_receipts_enabled, 0) AS read_receipts_enabled,
              COALESCE(s.read_receipts_enabled, 1) AS user_read_receipts_enabled
       FROM chat_messages m
       JOIN chat_message_recipients r ON r.message_id = m.id
       LEFT JOIN chat_user_settings s ON s.user_id = r.user_id
       WHERE m.group_id = ? AND m.sender_id = ? AND m.id IN (${messagePlaceholders})`
    ).bind(groupId, user.userId, ...timelineMessageIds).all<ChatRecipientDeviceReceipt & { message_id: string }>();
    const receiptDevicesByMessage = new Map<string, ChatRecipientDeviceReceipt[]>();
    for (const row of receiptRows.results || []) {
      const messageKey = String(row.message_id);
      const devices = receiptDevicesByMessage.get(messageKey) ?? [];
      devices.push(row);
      receiptDevicesByMessage.set(messageKey, devices);
    }
    for (const [messageId, devices] of receiptDevicesByMessage) {
      receiptByMessage.set(messageId, aggregateChatRecipientDevices(devices));
    }

    const pinSql = 'SELECT message_id FROM chat_message_pins WHERE group_id = ? AND message_id IN (' + messagePlaceholders + ')';
    const pinRows = await env.DB.prepare(pinSql).bind(groupId, ...timelineMessageIds).all<{ message_id: string }>();
    for (const row of pinRows.results || []) pinnedMessageIds.add(String(row.message_id));

    const reactionRows = await env.DB.prepare(
      `SELECT r.message_id, r.emoji, COUNT(*) AS reaction_count,
              MAX(CASE WHEN r.user_id = ? THEN 1 ELSE 0 END) AS reacted_by_me
       FROM chat_message_reactions r
       JOIN chat_messages m ON m.id = r.message_id
       WHERE m.group_id = ? AND m.deleted_at IS NULL AND m.id IN (${messagePlaceholders})
       GROUP BY r.message_id, r.emoji
       ORDER BY MIN(r.created_at) ASC`
    ).bind(user.userId, groupId, ...timelineMessageIds).all<any>();
    for (const row of reactionRows.results || []) {
      const key = String(row.message_id);
      const items = reactionsByMessage.get(key) ?? [];
      items.push({ emoji: String(row.emoji), count: Number(row.reaction_count ?? 0), reactedByMe: Number(row.reacted_by_me ?? 0) === 1 });
      reactionsByMessage.set(key, items);
    }
  }

  return jsonResponse({
    success: true,
    messages: rows.map(row => {
      const stats = row.sender_id === user.userId ? receiptByMessage.get(String(row.id)) : undefined;
      return mapChatMessage({
        ...row,
        delivery_status: stats?.status ?? 'SENT_TO_SERVER',
        recipient_count: stats?.recipientCount ?? 0,
        delivered_count: stats?.deliveredCount ?? 0,
        read_count: stats?.readCount ?? 0,
        read_receipt_eligible_count: stats?.readReceiptEligibleCount ?? 0,
        reactions: reactionsByMessage.get(String(row.id)) ?? [],
        is_pinned: pinnedMessageIds.has(String(row.id)) ? 1 : 0,
      });
    }),
  });
}

export async function handlePostGroupMessage(groupId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const sendPermission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);
  if (!sendPermission.allowed) {
    return errorResponse('READ_ONLY_GROUP', 'هذه المجموعة مخصصة للقراءة للطلاب. الإرسال متاح للأساتذة المعتمدين وإدارة المدرسة فقط.', 403);
  }

  const contentLength = Number(request.headers.get('Content-Length') || 0);
  if (Number.isFinite(contentLength) && contentLength > MAX_CHAT_BODY_BYTES) {
    return errorResponse('MESSAGE_BODY_TOO_LARGE', 'حجم طلب الرسالة أكبر من الحد المسموح.', 413);
  }
  const bodyRead = await readChatRequestBody(request.body);
  if (!bodyRead.ok) {
    return bodyRead.reason === 'TOO_LARGE'
      ? errorResponse('MESSAGE_BODY_TOO_LARGE', 'حجم طلب الرسالة أكبر من الحد المسموح.', 413)
      : errorResponse('INVALID_INPUT', 'تعذر قراءة نص الرسالة.', 400);
  }

  let parsed: unknown;
  try { parsed = JSON.parse(bodyRead.text) as unknown; } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب الرسالة غير صالحة.', 400);
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return errorResponse('INVALID_INPUT', 'صيغة طلب الرسالة غير صالحة.', 400);
  }

  const body = parsed as { id?: unknown; text?: unknown; messageText?: unknown; message?: unknown; replyToMessageId?: unknown; mentionUserIds?: unknown };
  const validation = validateChatMessageText(body.text ?? body.messageText ?? body.message);
  if (!validation.valid) return errorResponse(validation.code, validation.message, 400);
  const text = validation.text;
  const mentionValidation = await validateGroupChatMentionSelection(env, groupId, user.userId, text, body.mentionUserIds);
  if (!mentionValidation.valid) return errorResponse(mentionValidation.code, mentionValidation.message, 400);
  const messageId = typeof body.id === 'string' && body.id.trim() ? body.id.trim() : generateId('msg');
  if (messageId.length > 128) return errorResponse('INVALID_MESSAGE_ID', 'معرّف الرسالة غير صالح.', 400);

  const replyToMessageId = body.replyToMessageId == null ? null : body.replyToMessageId;
  if (replyToMessageId !== null) {
    if (typeof replyToMessageId !== 'string' || !replyToMessageId.trim() || replyToMessageId.length > 128) {
      return errorResponse('INVALID_REPLY_TARGET', 'الرسالة المرجعية غير صالحة.', 400);
    }
    const parent = await env.DB.prepare(
      `SELECT id FROM chat_messages WHERE id = ? AND group_id = ? AND deleted_at IS NULL LIMIT 1`
    ).bind(replyToMessageId, groupId).first<{ id: string }>();
    if (!parent) return errorResponse('REPLY_TARGET_NOT_FOUND', 'الرسالة التي تحاول الرد عليها غير موجودة في هذه المجموعة.', 404);
  }

  const chatStub = env.CHAT.get(env.CHAT.idFromName(groupId));
  let rateResponse: Response;
  try {
    rateResponse = await chatStub.fetch(new Request('http://internal/rate-limit', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ userId: user.userId }),
    }));
  } catch {
    return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إرسال الرسائل. حاول مجدداً.', 503);
  }
  if (rateResponse.status === 429) return errorResponse('RATE_LIMIT_EXCEEDED', 'أرسلت رسائل كثيرة خلال وقت قصير. انتظر قليلاً ثم حاول مجدداً.', 429);
  if (!rateResponse.ok) return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إرسال الرسائل. حاول مجدداً.', 503);
  let rateBody: { allowed?: boolean };
  try { rateBody = await rateResponse.json() as { allowed?: boolean }; } catch {
    return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إرسال الرسائل. حاول مجدداً.', 503);
  }
  if (rateBody.allowed !== true) return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إرسال الرسائل. حاول مجدداً.', 503);

  const now = Date.now();
  const gradeNameMap: Record<number, string> = { 7: 'سابع', 8: 'ثامن', 9: 'تاسع', 10: 'أول ثانوي', 11: 'ثاني ثانوي', 12: 'ثالث ثانوي' };
  const senderGradeSection = normalizeRole(user.role) === Role.ADMIN
    ? 'الإدارة المدرسية'
    : String(gradeNameMap[user.gradeId] || user.gradeId) + ' — ' + user.sectionId;

  let persistence: PersistGroupChatMessageResult;
  try {
    persistence = await persistGroupChatMessageAndSnapshot(env, {
      id: messageId,
      groupId,
      senderId: user.userId,
      senderName: user.fullName,
      senderGradeSection,
      text,
      timestamp: now,
      replyToMessageId: typeof replyToMessageId === 'string' ? replyToMessageId : null,
      mentionUserIds: mentionValidation.userIds,
    });
  } catch {
    return errorResponse('CHAT_PERSISTENCE_FAILED', 'تعذر حفظ الرسالة وإعداد مستلميها. أعد المحاولة.', 503);
  }
  if (persistence.conflict) {
    return errorResponse('MESSAGE_ID_CONFLICT', 'معرّف الرسالة مستخدم مسبقاً لرسالة أخرى. لم يتم تأكيد الإرسال.', 409);
  }

  const stats = persistence.receiptStats;
  const messagePayload = {
    id: messageId, groupId, senderId: user.userId, senderName: user.fullName,
    senderGradeSection, text, timestamp: persistence.timestamp, replyToMessageId,
    mentionUserIds: mentionValidation.userIds,
    messageType: 'USER', status: stats.status,
    recipientCount: stats.recipientCount, deliveredCount: stats.deliveredCount,
    readCount: stats.readCount, readReceiptEligibleCount: stats.readReceiptEligibleCount,
    editedAt: null, deletedAt: null, reactions: [],
  };

  if (persistence.wasInserted) {
    try {
      await chatStub.fetch(new Request('http://internal/broadcast', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ type: 'chat_message', ...messagePayload }),
      }));
    } catch {
      // D1 is authoritative; clients reconcile the new message from history after reconnect.
    }
  }
  return jsonResponse({ success: true, message: messagePayload });
}

export async function handleDeleteGroupMessage(groupId: string, messageId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  if (!messageId.trim() || messageId.length > 128) return errorResponse('INVALID_MESSAGE_ID', 'معرّف الرسالة المطلوب حذفها غير صالح.', 400);

  const message = await env.DB.prepare(
    `SELECT sender_id, deleted_at FROM chat_messages WHERE id = ? AND group_id = ?`
  ).bind(messageId, groupId).first<{ sender_id: string; deleted_at: number | null }>();
  if (!message) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة', 404);
  if (message.deleted_at != null) return jsonResponse({ success: true, groupId, messageId, deletedAt: message.deleted_at });

  const isOwner = message.sender_id === user.userId;
  const canModerate = await hasPermission(user, Permission.DELETE_ANY_CHAT_MESSAGE, { db: env.DB, groupId, resourceOwnerId: message.sender_id });
  if (!isOwner && !canModerate) return errorResponse('FORBIDDEN', 'لا تملك صلاحية حذف هذه الرسالة', 403);

  const rateError = chatRateLimitError(await consumeGroupChatActionRateLimit(groupId, user.userId, env));
  if (rateError) return rateError;

  const deletedAt = Date.now();
  let deletionResults: D1Result[];
  try {
    deletionResults = await env.DB.batch([
      env.DB.prepare(
        "UPDATE chat_messages SET text = '', deleted_at = ? " +
        "WHERE id = ? AND group_id = ? AND deleted_at IS NULL"
      ).bind(deletedAt, messageId, groupId),
      env.DB.prepare(
        "DELETE FROM chat_message_pins WHERE group_id = ? AND message_id = ?"
      ).bind(groupId, messageId),
      env.DB.prepare(
        "DELETE FROM chat_message_reactions WHERE message_id = ?"
      ).bind(messageId),
      env.DB.prepare(
        "DELETE FROM chat_message_edits WHERE message_id = ?"
      ).bind(messageId),
      env.DB.prepare(
        "DELETE FROM media_blobs WHERE id IN (SELECT media_id FROM group_chat_attachments WHERE message_id = ?)"
      ).bind(messageId),
    ]);
  } catch {
    return errorResponse('MESSAGE_DELETE_FAILED', 'تعذر حذف الرسالة وبياناتها التابعة بصورة آمنة.', 503);
  }
  if (deletionResults[0]?.meta?.changes !== 1) {
    const current = await env.DB.prepare(
      "SELECT deleted_at FROM chat_messages WHERE id = ? AND group_id = ? LIMIT 1"
    ).bind(messageId, groupId).first<{ deleted_at: number | null }>();
    if (!current) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة.', 404);
    if (current.deleted_at != null) {
      return jsonResponse({ success: true, groupId, messageId, deletedAt: current.deleted_at });
    }
    return errorResponse('MESSAGE_CHANGED', 'تغيرت الرسالة قبل إتمام الحذف. حدّث المحادثة وحاول مجدداً.', 409);
  }

  try {
    const doStub = env.CHAT.get(env.CHAT.idFromName(groupId));
    await doStub.fetch(new Request('http://internal/broadcast', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'message_deleted', groupId, messageId, deletedAt, deletedBy: user.userId }),
    }));
  } catch {
    // The tombstone is authoritative; disconnected clients reconcile through history.
  }
  return jsonResponse({ success: true, groupId, messageId, deletedAt, message: 'تم حذف الرسالة للجميع' });
}

export async function handleEditGroupMessage(groupId: string, messageId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const permission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);
  if (!permission.allowed) return errorResponse('READ_ONLY_GROUP', 'لا يمكنك تعديل الرسائل في هذه المجموعة.', 403);
  if (!messageId.trim() || messageId.length > 128) return errorResponse('INVALID_MESSAGE_ID', 'معرّف الرسالة غير صالح.', 400);

  const bodyRead = await readChatRequestBody(request.body);
  if (!bodyRead.ok) return errorResponse('MESSAGE_BODY_TOO_LARGE', 'حجم طلب تعديل الرسالة أكبر من الحد المسموح.', 413);
  let body: any;
  try { body = JSON.parse(bodyRead.text); } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب التعديل غير صالحة.', 400);
  }
  const validation = validateChatMessageText(body?.text);
  if (!validation.valid) return errorResponse(validation.code, validation.message, 400);

  const message = await env.DB.prepare(
    `SELECT sender_id, text, timestamp, deleted_at
     FROM chat_messages WHERE id = ? AND group_id = ? LIMIT 1`
  ).bind(messageId, groupId).first<{ sender_id: string; text: string; timestamp: number; deleted_at: number | null }>();
  if (!message || message.deleted_at != null) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة أو حُذفت.', 404);
  if (message.sender_id !== user.userId) return errorResponse('FORBIDDEN', 'يمكنك تعديل رسائلك أنت فقط.', 403);
  const now = Date.now();
  if (now - message.timestamp > CHAT_MESSAGE_EDIT_WINDOW_MS) return errorResponse('EDIT_WINDOW_EXPIRED', 'انتهت مهلة تعديل الرسالة (15 دقيقة).', 409);
  if (message.text === validation.text) return jsonResponse({ success: true, messageId, text: message.text, editedAt: null, unchanged: true });
  const rateError = chatRateLimitError(await consumeGroupChatActionRateLimit(groupId, user.userId, env));
  if (rateError) return rateError;

  const editId = generateId('cedit');
  let editResults: D1Result[];
  try {
    editResults = await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO chat_message_edits (id, message_id, actor_id, previous_text, updated_text, edited_at)
         SELECT ?, ?, ?, ?, ?, ?
         WHERE EXISTS (
           SELECT 1 FROM chat_messages
           WHERE id = ? AND group_id = ? AND sender_id = ?
             AND timestamp = ? AND text = ? AND deleted_at IS NULL
         )`
      ).bind(
        editId, messageId, user.userId, message.text, validation.text, now,
        messageId, groupId, user.userId, message.timestamp, message.text
      ),
      env.DB.prepare(
        `UPDATE chat_messages SET text = ?, edited_at = ?
         WHERE id = ? AND group_id = ? AND sender_id = ?
           AND timestamp = ? AND text = ? AND deleted_at IS NULL`
      ).bind(validation.text, now, messageId, groupId, user.userId, message.timestamp, message.text),
    ]);
  } catch {
    return errorResponse('MESSAGE_EDIT_FAILED', 'تعذر حفظ تعديل الرسالة وسجله. لم يتم تغيير الرسالة.', 503);
  }
  if (editResults[0]?.meta?.changes !== 1 || editResults[1]?.meta?.changes !== 1) {
    return errorResponse('MESSAGE_CHANGED', 'تغيرت الرسالة قبل حفظ التعديل. حدّث المحادثة وحاول مجدداً.', 409);
  }

  try {
    const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
    await stub.fetch(new Request('http://internal/broadcast', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'message_edited', groupId, messageId, text: validation.text, editedAt: now }),
    }));
  } catch {}
  return jsonResponse({ success: true, groupId, messageId, text: validation.text, editedAt: now });
}

export async function handleGetGroupMessageEdits(groupId: string, messageId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const message = await env.DB.prepare(
    "SELECT id, deleted_at FROM chat_messages WHERE id = ? AND group_id = ?"
  ).bind(messageId, groupId).first<{ id: string; deleted_at: number | null }>();
  if (!message || message.deleted_at != null) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة أو حُذفت.', 404);
  const edits = await env.DB.prepare(
    `SELECT e.id, e.previous_text AS previousText, e.updated_text AS updatedText,
            e.edited_at AS editedAt, e.actor_id AS actorId, u.full_name AS actorName
     FROM chat_message_edits e JOIN users u ON u.id = e.actor_id
     WHERE e.message_id = ? ORDER BY e.edited_at ASC`
  ).bind(messageId).all<any>();
  return jsonResponse({ success: true, messageId, edits: edits.results || [] });
}

export async function handleToggleGroupMessageReaction(groupId: string, messageId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  if (!messageId.trim() || messageId.length > 128) return errorResponse('INVALID_MESSAGE_ID', 'معرّف الرسالة غير صالح.', 400);
  const bodyRead = await readChatRequestBody(request.body);
  if (!bodyRead.ok) return errorResponse('MESSAGE_BODY_TOO_LARGE', 'حجم طلب التفاعل أكبر من الحد المسموح.', 413);
  let body: any;
  try { body = JSON.parse(bodyRead.text); } catch {
    return errorResponse('INVALID_INPUT', 'صيغة التفاعل غير صالحة.', 400);
  }
  const emoji = typeof body?.emoji === 'string' ? body.emoji : '';
  if (!(CHAT_REACTION_EMOJIS as readonly string[]).includes(emoji)) return errorResponse('INVALID_REACTION', 'رمز التفاعل غير مدعوم.', 400);
  if (typeof body?.active !== 'boolean') return errorResponse('INVALID_INPUT', 'حالة التفاعل المطلوبة غير صالحة.', 400);
  const message = await env.DB.prepare(
    `SELECT id FROM chat_messages WHERE id = ? AND group_id = ? AND deleted_at IS NULL LIMIT 1`
  ).bind(messageId, groupId).first();
  if (!message) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة أو حُذفت.', 404);
  const rateError = chatRateLimitError(await consumeGroupChatActionRateLimit(groupId, user.userId, env));
  if (rateError) return rateError;

  let changed = false;
  if (body.active) {
    const inserted = await env.DB.prepare(
      `INSERT OR IGNORE INTO chat_message_reactions (message_id, user_id, emoji, created_at)
       VALUES (?, ?, ?, ?)`
    ).bind(messageId, user.userId, emoji, Date.now()).run();
    changed = inserted.meta?.changes === 1;
  } else {
    const removed = await env.DB.prepare(
      `DELETE FROM chat_message_reactions WHERE message_id = ? AND user_id = ? AND emoji = ?`
    ).bind(messageId, user.userId, emoji).run();
    changed = removed.meta?.changes === 1;
  }
  const active = body.active;
  const rows = await env.DB.prepare(
    `SELECT emoji, COUNT(*) AS reaction_count,
            MAX(CASE WHEN user_id = ? THEN 1 ELSE 0 END) AS reacted_by_me
     FROM chat_message_reactions WHERE message_id = ?
     GROUP BY emoji ORDER BY MIN(created_at) ASC`
  ).bind(user.userId, messageId).all<any>();
  const reactions = (rows.results || []).map(row => ({
    emoji: String(row.emoji),
    count: Number(row.reaction_count ?? 0),
    reactedByMe: Number(row.reacted_by_me ?? 0) === 1,
  }));
  try {
    const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
    await stub.fetch(new Request('http://internal/broadcast', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'message_reactions_updated', groupId, messageId, reactions }),
    }));
  } catch {}
  return jsonResponse({ success: true, groupId, messageId, active, unchanged: !changed, reactions });
}

export async function handleGetChatSettings(user: UserContext, env: Env): Promise<Response> {
  const settings = await env.DB.prepare(
    `SELECT read_receipts_enabled AS readReceiptsEnabled,
            notifications_enabled AS notificationsEnabled,
            quiet_hours_enabled AS quietHoursEnabled,
            quiet_hours_start_minute AS quietHoursStartMinute,
            quiet_hours_end_minute AS quietHoursEndMinute,
            time_zone AS timeZone
     FROM chat_user_settings WHERE user_id = ?`
  ).bind(user.userId).first<{
    readReceiptsEnabled: number;
    notificationsEnabled: number;
    quietHoursEnabled: number;
    quietHoursStartMinute: number;
    quietHoursEndMinute: number;
    timeZone: string;
  }>();
  return jsonResponse({
    success: true,
    settingsConfigured: settings !== null,
    readReceiptsEnabled: settings ? Number(settings.readReceiptsEnabled) === 1 : true,
    notificationsEnabled: settings ? Number(settings.notificationsEnabled) === 1 : true,
    quietHoursEnabled: settings ? Number(settings.quietHoursEnabled) === 1 : false,
    quietHoursStartMinute: settings?.quietHoursStartMinute ?? 1320,
    quietHoursEndMinute: settings?.quietHoursEndMinute ?? 420,
    timeZone: settings?.timeZone ?? 'UTC',
  });
}

export async function handleUpdateChatSettings(user: UserContext, request: Request, env: Env): Promise<Response> {
  const bodyRead = await readChatRequestBody(request.body);
  if (!bodyRead.ok) return errorResponse('MESSAGE_BODY_TOO_LARGE', 'إعدادات المحادثات أكبر من الحد المسموح.', 413);
  let body: any;
  try { body = JSON.parse(bodyRead.text); } catch {
    return errorResponse('INVALID_INPUT', 'بيانات الإعدادات غير صالحة.', 400);
  }
  const readReceiptsEnabled = typeof body?.readReceiptsEnabled === 'boolean' ? body.readReceiptsEnabled : null;
  const notificationsEnabled = typeof body?.notificationsEnabled === 'boolean' ? body.notificationsEnabled : null;
  const quietHoursEnabled = typeof body?.quietHoursEnabled === 'boolean' ? body.quietHoursEnabled : null;
  const hasQuietHoursFields = ['quietHoursStartMinute', 'quietHoursEndMinute', 'timeZone']
    .some(key => Object.prototype.hasOwnProperty.call(body || {}, key));
  let quietStart: number | null = null;
  let quietEnd: number | null = null;
  let timeZone: string | null = null;
  if (quietHoursEnabled !== null || hasQuietHoursFields) {
    if (quietHoursEnabled === null ||
        !Number.isInteger(body.quietHoursStartMinute) ||
        body.quietHoursStartMinute < 0 || body.quietHoursStartMinute > 1439 ||
        !Number.isInteger(body.quietHoursEndMinute) ||
        body.quietHoursEndMinute < 0 || body.quietHoursEndMinute > 1439 ||
        body.quietHoursStartMinute === body.quietHoursEndMinute ||
        !isValidIanaTimeZone(body.timeZone)) {
      return errorResponse('INVALID_QUIET_HOURS', 'أوقات الهدوء أو المنطقة الزمنية غير صالحة.', 422);
    }
    quietStart = body.quietHoursStartMinute;
    quietEnd = body.quietHoursEndMinute;
    timeZone = body.timeZone;
  }
  if (readReceiptsEnabled === null && notificationsEnabled === null && quietHoursEnabled === null) {
    return errorResponse('INVALID_INPUT', 'لم يتم تحديد إعداد صالح للتحديث.', 400);
  }
  const now = Date.now();
  await env.DB.prepare(
    `INSERT INTO chat_user_settings (
       user_id, read_receipts_enabled, notifications_enabled,
       quiet_hours_enabled, quiet_hours_start_minute, quiet_hours_end_minute, time_zone, updated_at
     ) VALUES (?, COALESCE(?, 1), COALESCE(?, 1), COALESCE(?, 0),
               COALESCE(?, 1320), COALESCE(?, 420), COALESCE(?, 'UTC'), ?)
     ON CONFLICT(user_id) DO UPDATE SET
       read_receipts_enabled = COALESCE(?, chat_user_settings.read_receipts_enabled),
       notifications_enabled = COALESCE(?, chat_user_settings.notifications_enabled),
       quiet_hours_enabled = COALESCE(?, chat_user_settings.quiet_hours_enabled),
       quiet_hours_start_minute = COALESCE(?, chat_user_settings.quiet_hours_start_minute),
       quiet_hours_end_minute = COALESCE(?, chat_user_settings.quiet_hours_end_minute),
       time_zone = COALESCE(?, chat_user_settings.time_zone),
       updated_at = excluded.updated_at`
  ).bind(
    user.userId,
    readReceiptsEnabled === null ? null : (readReceiptsEnabled ? 1 : 0),
    notificationsEnabled === null ? null : (notificationsEnabled ? 1 : 0),
    quietHoursEnabled === null ? null : (quietHoursEnabled ? 1 : 0),
    quietStart, quietEnd, timeZone, now,
    readReceiptsEnabled === null ? null : (readReceiptsEnabled ? 1 : 0),
    notificationsEnabled === null ? null : (notificationsEnabled ? 1 : 0),
    quietHoursEnabled === null ? null : (quietHoursEnabled ? 1 : 0),
    quietStart, quietEnd, timeZone,
  ).run();
  return handleGetChatSettings(user, env);
}











export async function handleSetGroupMessagePin(
  groupId: string,
  messageId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  if (!messageId.trim() || messageId.length > 128) {
    return errorResponse('INVALID_MESSAGE_ID', 'معرّف الرسالة غير صالح.', 400);
  }

  const bodyRead = await readChatRequestBody(request.body);
  if (!bodyRead.ok) return errorResponse('MESSAGE_BODY_TOO_LARGE', 'حجم طلب تثبيت الرسالة أكبر من الحد المسموح.', 413);
  let body: any;
  try { body = JSON.parse(bodyRead.text); } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب تثبيت الرسالة غير صالحة.', 400);
  }
  if (typeof body?.pinned !== 'boolean') {
    return errorResponse('INVALID_INPUT', 'يجب تحديد حالة التثبيت المطلوبة.', 400);
  }

  const message = await env.DB.prepare(
    `SELECT id FROM chat_messages
     WHERE id = ? AND group_id = ? AND topic_id IS NULL AND deleted_at IS NULL LIMIT 1`
  ).bind(messageId, groupId).first<{ id: string }>();
  if (!message) return errorResponse('MESSAGE_NOT_FOUND', 'الرسالة غير موجودة أو حُذفت من الخط الزمني العام.', 404);

  const actorGlobalRole = normalizeRole(user.role);
  const hasGlobalPinPrivilege = actorGlobalRole === Role.ADMIN || actorGlobalRole === Role.SYSTEM_OWNER;
  const membership = hasGlobalPinPrivilege
    ? { member_role: actorGlobalRole, global_role: actorGlobalRole }
    : await env.DB.prepare(
        `SELECT gm.role AS member_role, u.role AS global_role
         FROM group_members gm
         JOIN users u ON u.id = gm.user_id
         WHERE gm.group_id = ? AND gm.user_id = ? AND gm.status = 'ACTIVE'
         LIMIT 1`
      ).bind(groupId, user.userId).first<{ member_role: string; global_role: string }>();
  if (!membership) return errorResponse('FORBIDDEN', 'Pinning messages is available to active group moderators and administrators only.', 403);

  const privilegedRoles = new Set<Role>([Role.TEACHER, Role.ADMIN, Role.MODERATOR, Role.SYSTEM_OWNER]);
  const canPin = privilegedRoles.has(normalizeRole(membership.global_role)) ||
    privilegedRoles.has(normalizeRole(membership.member_role));
  if (!canPin) return errorResponse('FORBIDDEN', 'تثبيت الرسائل متاح لمشرفي المجموعة وإدارتها فقط.', 403);

  const rateError = chatRateLimitError(await consumeGroupChatActionRateLimit(groupId, user.userId, env));
  if (rateError) return rateError;

  const now = Date.now();
  let changed = false;
  let pinnedAt: number | null = null;
  if (body.pinned) {
    const pinResult = await env.DB.prepare(
      `INSERT OR IGNORE INTO chat_message_pins (group_id, message_id, pinned_by, pinned_at)
       SELECT ?, ?, ?, ?
       WHERE (SELECT COUNT(*) FROM chat_message_pins WHERE group_id = ?) < 5`
    ).bind(groupId, messageId, user.userId, now, groupId).run();
    changed = pinResult.meta?.changes === 1;
    if (changed) {
      pinnedAt = now;
    } else {
      const existing = await env.DB.prepare(
        `SELECT pinned_at FROM chat_message_pins WHERE group_id = ? AND message_id = ?`
      ).bind(groupId, messageId).first<{ pinned_at: number }>();
      if (!existing) {
        return errorResponse('PIN_LIMIT_REACHED', 'وصلت المجموعة إلى الحد الأقصى للرسائل المثبتة (5).', 409);
      }
      pinnedAt = Number(existing.pinned_at);
    }
  } else {
    const unpinResult = await env.DB.prepare(
      `DELETE FROM chat_message_pins WHERE group_id = ? AND message_id = ?`
    ).bind(groupId, messageId).run();
    changed = unpinResult.meta?.changes === 1;
    pinnedAt = null;
  }

  if (changed) {
    await recordGroupSystemEvent(env, {
      groupId,
      eventType: body.pinned ? 'MESSAGE_PINNED' : 'MESSAGE_UNPINNED',
      actorId: user.userId,
      payload: {
        messageId,
        displayText: body.pinned
          ? 'ثبّت مشرف رسالة في المحادثة.'
          : 'أزال مشرف تثبيت رسالة من المحادثة.',
      },
    });
    try {
      const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
      await stub.fetch(new Request('http://internal/broadcast', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ type: 'message_pin_update', groupId, messageId, isPinned: body.pinned, pinnedAt }),
      }));
    } catch {
      // The pins table is authoritative; clients reconcile from history on reconnect.
    }
  }

  return jsonResponse({ success: true, groupId, messageId, isPinned: body.pinned, pinnedAt, unchanged: !changed });
}

export async function handleSearchGroupMessages(
  groupId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  if (!groupId || groupId.length > 128) {
    return errorResponse('INVALID_GROUP', 'المجموعة المطلوبة غير صالحة.', 400);
  }

  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;

  const url = new URL(request.url);
  const rawQuery = (url.searchParams.get('q') ?? '').normalize('NFKC').trim();
  const queryLength = Array.from(rawQuery).length;
  if (queryLength < 2 || queryLength > 80 || /[\u0000-\u001f\u007f]/.test(rawQuery)) {
    return errorResponse('INVALID_SEARCH_QUERY', 'يجب أن يكون نص البحث بين حرفين و80 حرفاً.', 422);
  }

  const senderId = (url.searchParams.get('senderId') ?? '').trim();
  if (senderId.length > 128) {
    return errorResponse('INVALID_SEARCH_FILTER', 'معرّف المرسل غير صالح.', 422);
  }

  const parseOptionalTimestamp = (name: string): number | null | false => {
    const raw = url.searchParams.get(name);
    if (raw == null || raw === '') return null;
    if (!/^\d{1,16}$/.test(raw)) return false;
    const value = Number(raw);
    return Number.isSafeInteger(value) && value >= 0 ? value : false;
  };
  const from = parseOptionalTimestamp('from');
  const to = parseOptionalTimestamp('to');
  if (from === false || to === false || (from != null && to != null && from > to)) {
    return errorResponse('INVALID_SEARCH_DATE_RANGE', 'نطاق التاريخ غير صالح.', 422);
  }

  const rawLimit = url.searchParams.get('limit');
  const limit = rawLimit == null ? 25 : Number(rawLimit);
  if (!Number.isInteger(limit) || limit < 1 || limit > 50) {
    return errorResponse('INVALID_SEARCH_LIMIT', 'عدد النتائج يجب أن يكون بين 1 و50.', 422);
  }

  const beforeTimestampRaw = url.searchParams.get('beforeTimestamp');
  const beforeIdRaw = url.searchParams.get('beforeId');
  const hasCursor = beforeTimestampRaw != null || beforeIdRaw != null;
  let beforeTimestamp: number | null = null;
  let beforeId: string | null = null;
  if (hasCursor) {
    if (!beforeTimestampRaw || !beforeIdRaw || !/^\d{1,16}$/.test(beforeTimestampRaw) || beforeIdRaw.length > 128) {
      return errorResponse('INVALID_SEARCH_CURSOR', 'مؤشر صفحة البحث غير صالح.', 422);
    }
    beforeTimestamp = Number(beforeTimestampRaw);
    beforeId = beforeIdRaw;
    if (!Number.isSafeInteger(beforeTimestamp) || beforeTimestamp < 0 || !beforeId.trim()) {
      return errorResponse('INVALID_SEARCH_CURSOR', 'مؤشر صفحة البحث غير صالح.', 422);
    }
  }

  const rateError = chatRateLimitError(await consumeGroupChatActionRateLimit(groupId, user.userId, env));
  if (rateError) return rateError;

  // Escape LIKE metacharacters so user input is treated literally, never as a pattern.
  const escapedQuery = rawQuery.replace(/[\\%_]/g, value => '\\' + value);
  const pattern = '%' + escapedQuery + '%';
  const conditions = [
    'm.group_id = ?',
    'm.deleted_at IS NULL',
    "COALESCE(m.message_type, 'USER') <> 'SYSTEM'",
    'm.topic_id IS NULL',
    "(COALESCE(m.text, '') LIKE ? ESCAPE '\\' OR COALESCE(a.file_name, '') LIKE ? ESCAPE '\\')",
  ];
  const bindings: unknown[] = [groupId, pattern, pattern];

  if (senderId) {
    conditions.push('m.sender_id = ?');
    bindings.push(senderId);
  }
  if (from != null) {
    conditions.push('m.timestamp >= ?');
    bindings.push(from);
  }
  if (to != null) {
    conditions.push('m.timestamp <= ?');
    bindings.push(to);
  }
  if (hasCursor) {
    conditions.push('(m.timestamp < ? OR (m.timestamp = ? AND m.id < ?))');
    bindings.push(beforeTimestamp, beforeTimestamp, beforeId);
  }

  try {
    const sql =
      'SELECT m.id, m.group_id, m.sender_id, m.sender_name, m.sender_grade_section, ' +
      'm.text, m.timestamp, m.reply_to_message_id, m.message_type, m.topic_id, m.edited_at, m.deleted_at, ' +
      'a.id AS attachment_id, a.file_name AS attachment_file_name, ' +
      'a.mime_type AS attachment_mime_type, a.file_size AS attachment_file_size ' +
      'FROM chat_messages m ' +
      'LEFT JOIN group_chat_attachments a ON a.message_id = m.id AND a.group_id = m.group_id ' +
      'WHERE ' + conditions.join(' AND ') +
      ' ORDER BY m.timestamp DESC, m.id DESC LIMIT ?';
    const result = await env.DB.prepare(sql).bind(...bindings, limit + 1).all<any>();

    const rows = result.results || [];
    const hasMore = rows.length > limit;
    const pageRows = rows.slice(0, limit);
    const last = pageRows[pageRows.length - 1];

    return jsonResponse({
      success: true,
      groupId,
      query: rawQuery,
      results: pageRows.map(row => mapChatMessage(row)),
      nextCursor: hasMore && last ? {
        beforeTimestamp: Number(last.timestamp),
        beforeId: String(last.id),
      } : null,
    });
  } catch (error) {
    console.error('[Group Chat Search] failed:', error);
    return errorResponse('GROUP_CHAT_SEARCH_UNAVAILABLE', 'تعذر البحث في سجل المحادثة حالياً.', 503);
  }
}
export async function handleGetGroupMessagePins(
  groupId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  if (!groupId || groupId.length > 128) {
    return errorResponse('INVALID_GROUP', 'المجموعة المطلوبة غير صالحة.', 400);
  }

  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;

  const rateError = chatRateLimitError(
    await consumeGroupChatActionRateLimit(groupId, user.userId, env)
  );
  if (rateError) return rateError;

  try {
    const result = await env.DB.prepare(
      `SELECT m.id, m.group_id, m.sender_id, m.sender_name, m.sender_grade_section,
              m.text, m.timestamp, m.reply_to_message_id, m.message_type,
              m.edited_at, m.deleted_at,
              a.id AS attachment_id, a.file_name AS attachment_file_name,
              a.mime_type AS attachment_mime_type, a.file_size AS attachment_file_size,
              p.pinned_by, p.pinned_at
       FROM chat_message_pins p
       JOIN chat_messages m ON m.id = p.message_id AND m.group_id = p.group_id
       LEFT JOIN group_chat_attachments a ON a.message_id = m.id AND a.group_id = m.group_id
       WHERE p.group_id = ? AND m.topic_id IS NULL AND m.deleted_at IS NULL
       ORDER BY p.pinned_at DESC, p.message_id ASC
       LIMIT 5`
    ).bind(groupId).all<any>();

    const pins = (result.results || []).map(row => ({
      ...mapChatMessage({ ...row, is_pinned: 1 }),
      pinnedBy: String(row.pinned_by),
      pinnedAt: Number(row.pinned_at),
    }));

    return jsonResponse({
      success: true,
      groupId,
      count: pins.length,
      maxPins: 5,
      pins,
    });
  } catch (error) {
    console.error('[Group Chat Pins] list failed:', error);
    return errorResponse('GROUP_CHAT_PINS_UNAVAILABLE', 'تعذر تحميل الرسائل المثبتة حالياً.', 503);
  }
}