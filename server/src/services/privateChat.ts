import { Env, UserContext } from '../env';
import { errorResponse, jsonResponse } from '../lib/response';
import { isWithinQuietHours } from '../lib/chatPreferences';

export const PRIVATE_MESSAGE_MAX_CODE_POINTS = 4000;
export const PRIVATE_MESSAGE_RATE_LIMIT_PER_MINUTE = 30;
export const PRIVATE_CHAT_REPORT_REASONS = [
  'HARASSMENT',
  'BULLYING',
  'SPAM',
  'INAPPROPRIATE_CONTENT',
  'THREATS',
  'OTHER',
] as const;

export type PrivateChatReportReason = typeof PRIVATE_CHAT_REPORT_REASONS[number];

interface PrivateConversationRow {
  id: string;
  participant_a_id: string;
  participant_b_id: string;
  created_at: number;
  updated_at: number;
  last_message_at: number | null;
}

interface PrivateConversationSettingsRow {
  muted_until: number | null;
  archived_at: number | null;
  last_read_at: number;
  notifications_enabled: number;
}

interface PrivateMessageRow {
  id: string;
  conversation_id: string;
  sender_id: string;
  body: string;
  client_nonce: string;
  created_at: number;
  edited_at: number | null;
  deleted_at: number | null;
  delivered_at: number | null;
  read_at: number | null;
  attachment_id?: string | null;
  attachment_file_name?: string | null;
  attachment_mime_type?: string | null;
  attachment_file_size?: number | null;
}

async function allowsPrivateMessageNotification(userId: string, now: number, env: Env): Promise<boolean> {
  const settings = await env.DB.prepare(
    `SELECT notifications_enabled, quiet_hours_enabled, quiet_hours_start_minute,
            quiet_hours_end_minute, time_zone
     FROM chat_user_settings WHERE user_id = ?`
  ).bind(userId).first<{
    notifications_enabled: number;
    quiet_hours_enabled: number;
    quiet_hours_start_minute: number;
    quiet_hours_end_minute: number;
    time_zone: string;
  }>();
  if (settings && Number(settings.notifications_enabled) !== 1) return false;
  if (!settings || Number(settings.quiet_hours_enabled) !== 1) return true;
  return !isWithinQuietHours(now, {
    enabled: true,
    startMinute: Number(settings.quiet_hours_start_minute),
    endMinute: Number(settings.quiet_hours_end_minute),
    timeZone: settings.time_zone,
  });
}

export function canonicalizePrivateParticipantPair(
  currentUserId: string,
  targetUserId: string,
): { participantAId: string; participantBId: string } | null {
  const current = currentUserId.trim();
  const target = targetUserId.trim();
  if (!current || !target || current === target) return null;
  return current < target
    ? { participantAId: current, participantBId: target }
    : { participantAId: target, participantBId: current };
}

export async function stablePrivateConversationId(participantAId: string, participantBId: string): Promise<string> {
  const pair = canonicalizePrivateParticipantPair(participantAId, participantBId);
  if (!pair) throw new Error('A private conversation requires two distinct participants');
  const payload = new TextEncoder().encode(`${pair.participantAId}\u0000${pair.participantBId}`);
  const digest = await crypto.subtle.digest('SHA-256', payload);
  const hex = Array.from(new Uint8Array(digest).slice(0, 16), byte => byte.toString(16).padStart(2, '0')).join('');
  return `pc_${hex}`;
}

export function validatePrivateMessageText(value: unknown): {
  valid: boolean;
  text?: string;
  code?: 'INVALID_MESSAGE' | 'MESSAGE_TOO_LONG';
} {
  if (typeof value !== 'string') return { valid: false, code: 'INVALID_MESSAGE' };
  const text = value.trim();
  if (!text || text.includes('\u0000')) return { valid: false, code: 'INVALID_MESSAGE' };
  if (Array.from(text).length > PRIVATE_MESSAGE_MAX_CODE_POINTS) {
    return { valid: false, code: 'MESSAGE_TOO_LONG' };
  }
  return { valid: true, text };
}

export function isPrivateChatReportReason(value: unknown): value is PrivateChatReportReason {
  return typeof value === 'string' && (PRIVATE_CHAT_REPORT_REASONS as readonly string[]).includes(value);
}

type PrivateJsonBodyResult =
  | { ok: true; body: Record<string, unknown> }
  | { ok: false; reason: 'TOO_LARGE' | 'UNREADABLE' | 'INVALID_JSON' };

const MAX_PRIVATE_CHAT_REQUEST_BYTES = 16 * 1024;

async function readJsonObject(request: Request): Promise<PrivateJsonBodyResult> {
  const declaredLength = Number(request.headers.get('content-length') || 0);
  if (Number.isFinite(declaredLength) && declaredLength > MAX_PRIVATE_CHAT_REQUEST_BYTES) {
    return { ok: false, reason: 'TOO_LARGE' };
  }
  if (!request.body) return { ok: false, reason: 'INVALID_JSON' };

  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      totalBytes += chunk.value.byteLength;
      if (totalBytes > MAX_PRIVATE_CHAT_REQUEST_BYTES) {
        try { await reader.cancel('Private chat request exceeds payload limit'); } catch {}
        return { ok: false, reason: 'TOO_LARGE' };
      }
      chunks.push(chunk.value);
    }
    const bytes = new Uint8Array(totalBytes);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    const decoded = new TextDecoder('utf-8', { fatal: true, ignoreBOM: false }).decode(bytes);
    const value: unknown = JSON.parse(decoded);
    if (!value || typeof value !== 'object' || Array.isArray(value)) return { ok: false, reason: 'INVALID_JSON' };
    return { ok: true, body: value as Record<string, unknown> };
  } catch {
    try { await reader.cancel(); } catch {}
    return { ok: false, reason: 'UNREADABLE' };
  } finally {
    try { reader.releaseLock(); } catch {}
  }
}

async function hasActiveSharedGroup(
  currentUserId: string,
  targetUserId: string,
  env: Env,
): Promise<boolean> {
  const row = await env.DB.prepare(
    `SELECT 1 AS allowed
     FROM group_members mine
     INNER JOIN group_members peer ON peer.group_id = mine.group_id
     WHERE mine.user_id = ? AND mine.status = 'ACTIVE'
       AND peer.user_id = ? AND peer.status = 'ACTIVE'
     LIMIT 1`
  ).bind(currentUserId, targetUserId).first<{ allowed: number }>();
  return !!row;
}

async function hasExistingPrivateConversation(
  currentUserId: string,
  targetUserId: string,
  env: Env,
): Promise<boolean> {
  const pair = canonicalizePrivateParticipantPair(currentUserId, targetUserId);
  if (!pair) return false;
  const row = await env.DB.prepare(
    `SELECT 1 AS present FROM private_conversations
     WHERE participant_a_id = ? AND participant_b_id = ? LIMIT 1`
  ).bind(pair.participantAId, pair.participantBId).first<{ present: number }>();
  return !!row;
}

async function isBlockedEitherDirection(
  currentUserId: string,
  peerUserId: string,
  env: Env,
): Promise<boolean> {
  const row = await env.DB.prepare(
    `SELECT 1 AS blocked FROM private_user_blocks
     WHERE (blocker_id = ? AND blocked_id = ?)
        OR (blocker_id = ? AND blocked_id = ?)
     LIMIT 1`
  ).bind(currentUserId, peerUserId, peerUserId, currentUserId).first<{ blocked: number }>();
  return !!row;
}

async function getConversationForParticipant(
  conversationId: string,
  userId: string,
  env: Env,
): Promise<(PrivateConversationRow & { peer_user_id: string }) | null> {
  if (!conversationId.trim()) return null;
  return env.DB.prepare(
    `SELECT id, participant_a_id, participant_b_id, created_at, updated_at, last_message_at,
            CASE WHEN participant_a_id = ? THEN participant_b_id ELSE participant_a_id END AS peer_user_id
     FROM private_conversations
     WHERE id = ? AND (participant_a_id = ? OR participant_b_id = ?)
     LIMIT 1`
  ).bind(userId, conversationId, userId, userId).first<PrivateConversationRow & { peer_user_id: string }>();
}

function privateConversationNotFound(): Response {
  return errorResponse('PRIVATE_CONVERSATION_NOT_FOUND', 'المحادثة الخاصة غير موجودة.', 404);
}

export async function handleListPrivateContacts(
  user: UserContext,
  env: Env,
): Promise<Response> {
  try {
    // Not a global directory: only active peers in a shared group are visible.
    const result = await env.DB.prepare(
      "SELECT DISTINCT peer.id AS user_id, peer.full_name, peer.grade_id, peer.section_id " +
      "FROM group_members mine " +
      "INNER JOIN group_members other ON other.group_id = mine.group_id AND other.status = 'ACTIVE' " +
      "INNER JOIN users peer ON peer.id = other.user_id " +
      "WHERE mine.user_id = ? AND mine.status = 'ACTIVE' AND other.user_id <> ? " +
      "AND NOT EXISTS (SELECT 1 FROM private_user_blocks b " +
      "WHERE (b.blocker_id = ? AND b.blocked_id = peer.id) " +
      "OR (b.blocker_id = peer.id AND b.blocked_id = ?)) " +
      "ORDER BY peer.full_name COLLATE NOCASE LIMIT 100"
    ).bind(user.userId, user.userId, user.userId, user.userId).all();
    return jsonResponse({ success: true, contacts: result.results || [] });
  } catch (error) {
    console.error('Private contact list failed:', error);
    return errorResponse('PRIVATE_CONTACTS_UNAVAILABLE', '???? ????? ???? ??????? ???????? ??????.', 503);
  }
}

export async function handleListPrivateConversations(
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const archived = new URL(request.url).searchParams.get('archived') === 'true' ? 1 : 0;
  try {
    const result = await env.DB.prepare(
      `SELECT c.id, c.created_at, c.updated_at, c.last_message_at,
              peer.id AS peer_user_id, peer.full_name AS peer_name,
              (SELECT m.body FROM private_messages m
               WHERE m.conversation_id = c.id ORDER BY m.created_at DESC, m.id DESC LIMIT 1) AS last_message,
              (SELECT COUNT(*) FROM private_message_receipts r
               INNER JOIN private_messages m ON m.id = r.message_id
               WHERE m.conversation_id = c.id AND r.user_id = ? AND r.read_at IS NULL) AS unread_count,
              s.muted_until, s.archived_at, s.notifications_enabled,
              EXISTS(SELECT 1 FROM private_user_blocks b WHERE b.blocker_id = ? AND b.blocked_id = peer.id) AS blocked_by_me,
              EXISTS(SELECT 1 FROM private_user_blocks b WHERE b.blocker_id = peer.id AND b.blocked_id = ?) AS blocked_by_peer
       FROM private_conversations c
       INNER JOIN users peer ON peer.id = CASE WHEN c.participant_a_id = ? THEN c.participant_b_id ELSE c.participant_a_id END
       LEFT JOIN private_conversation_settings s ON s.conversation_id = c.id AND s.user_id = ?
       WHERE (c.participant_a_id = ? OR c.participant_b_id = ?)
         AND ((? = 1 AND s.archived_at IS NOT NULL) OR (? = 0 AND s.archived_at IS NULL))
       ORDER BY COALESCE(c.last_message_at, c.updated_at, c.created_at) DESC
       LIMIT 100`
    ).bind(
      user.userId, user.userId, user.userId, user.userId, user.userId,
      user.userId, user.userId, archived, archived,
    ).all();
    return jsonResponse({ success: true, conversations: result.results || [] });
  } catch (error) {
    console.error('Private conversation list failed:', error);
    return errorResponse('PRIVATE_CONVERSATIONS_UNAVAILABLE', 'تعذر تحميل المحادثات الخاصة حالياً.', 503);
  }
}

export async function handleCreatePrivateConversation(
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const parsedBody = await readJsonObject(request);
  if (!parsedBody.ok) {
    return errorResponse(parsedBody.reason === 'TOO_LARGE' ? 'PRIVATE_CHAT_REQUEST_TOO_LARGE' : 'INVALID_REQUEST_BODY',
      parsedBody.reason === 'TOO_LARGE' ? '??? ??? ???????? ?????? ?????? ???? ???????.' : '?????? ????? ??? ?????.',
      parsedBody.reason === 'TOO_LARGE' ? 413 : 400);
  }
  const body = parsedBody.body;
  const targetUserId = typeof body.targetUserId === 'string' ? body.targetUserId.trim() : '';
  const pair = canonicalizePrivateParticipantPair(user.userId, targetUserId);
  if (!pair) return errorResponse('INVALID_PRIVATE_CHAT_TARGET', 'المستخدم المحدد غير صالح.', 422);

  try {
    const sharedGroup = await hasActiveSharedGroup(user.userId, targetUserId, env);
    const existingConversation = await env.DB.prepare(
      `SELECT id FROM private_conversations
       WHERE participant_a_id = ? AND participant_b_id = ? LIMIT 1`
    ).bind(pair.participantAId, pair.participantBId).first<{ id: string }>();
    if (!sharedGroup && !existingConversation) {
      return errorResponse('PRIVATE_CHAT_NOT_AVAILABLE', '?? ???? ??? ?????? ???? ?? ??? ??????.', 404);
    }
    if (await isBlockedEitherDirection(user.userId, targetUserId, env)) {
      return errorResponse('PRIVATE_CHAT_BLOCKED', '?? ???? ??? ?????? ???? ?? ??? ??????.', 403);
    }

    const now = Date.now();
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_CHAT_WRITE_UNAVAILABLE', '?? ???? ????? ???????? ?????? ????? ???? ??????.', 503);
    }
    // Concurrent creates for the same ordered pair share a deterministic ID,
    // so both settings inserts target the winning conversation row.
    const conversationId = existingConversation?.id
      || await stablePrivateConversationId(pair.participantAId, pair.participantBId);
    await env.DB.batch([
      env.DB.prepare(
        `INSERT OR IGNORE INTO private_conversations
         (id, participant_a_id, participant_b_id, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?)`
      ).bind(conversationId, pair.participantAId, pair.participantBId, now, now),
      env.DB.prepare(
        `INSERT OR IGNORE INTO private_conversation_settings
         (conversation_id, user_id, updated_at) VALUES (?, ?, ?)`
      ).bind(conversationId, pair.participantAId, now),
      env.DB.prepare(
        `INSERT OR IGNORE INTO private_conversation_settings
         (conversation_id, user_id, updated_at) VALUES (?, ?, ?)`
      ).bind(conversationId, pair.participantBId, now),
    ]);

    const conversation = await env.DB.prepare(
      `SELECT id, participant_a_id, participant_b_id, created_at, updated_at, last_message_at
       FROM private_conversations WHERE participant_a_id = ? AND participant_b_id = ? LIMIT 1`
    ).bind(pair.participantAId, pair.participantBId).first<PrivateConversationRow>();
    if (!conversation) return errorResponse('PRIVATE_CHAT_NOT_SAVED', 'لم يؤكد الخادم إنشاء المحادثة الخاصة.', 503);
    return jsonResponse({ success: true, conversation }, existingConversation ? 200 : 201);
  } catch (error) {
    console.error('Private conversation creation failed:', error);
    return errorResponse('PRIVATE_CHAT_CREATE_FAILED', 'تعذر إنشاء المحادثة الخاصة حالياً.', 503);
  }
}

export async function handleGetPrivateMessages(
  conversationId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    const result = await env.DB.prepare(
      `SELECT m.id, m.conversation_id, m.sender_id, m.body, m.client_nonce,
              m.created_at, m.edited_at, m.deleted_at,
              r.delivered_at, r.read_at,
              a.id AS attachment_id, a.file_name AS attachment_file_name,
              a.mime_type AS attachment_mime_type, a.file_size AS attachment_file_size
       FROM (
         SELECT * FROM private_messages
         WHERE conversation_id = ?
         ORDER BY created_at DESC, id DESC LIMIT 100
       ) m
       LEFT JOIN private_message_receipts r
         ON r.message_id = m.id
        AND r.user_id = CASE WHEN m.sender_id = ? THEN ? ELSE ? END
       LEFT JOIN private_chat_attachments a
         ON a.message_id = m.id AND a.deleted_at IS NULL
       ORDER BY m.created_at ASC, m.id ASC`
    ).bind(conversationId, user.userId, conversation.peer_user_id, user.userId).all<PrivateMessageRow>();
    return jsonResponse({ success: true, messages: result.results || [] });
  } catch (error) {
    console.error('Private message history failed:', error);
    return errorResponse('PRIVATE_MESSAGES_UNAVAILABLE', 'تعذر تحميل رسائل المحادثة الخاصة حالياً.', 503);
  }
}

export async function handleSendPrivateMessage(
  conversationId: string,
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const parsedBody = await readJsonObject(request);
  if (!parsedBody.ok) {
    return errorResponse(parsedBody.reason === 'TOO_LARGE' ? 'PRIVATE_CHAT_REQUEST_TOO_LARGE' : 'INVALID_REQUEST_BODY',
      parsedBody.reason === 'TOO_LARGE' ? '??? ??? ??????? ?????? ?????? ???? ???????.' : '?????? ????? ??? ?????.',
      parsedBody.reason === 'TOO_LARGE' ? 413 : 400);
  }
  const body = parsedBody.body;
  const validation = validatePrivateMessageText(body.text);
  if (!validation.valid) {
    const tooLong = validation.code === 'MESSAGE_TOO_LONG';
    return errorResponse(
      tooLong ? 'PRIVATE_MESSAGE_TOO_LONG' : 'INVALID_PRIVATE_MESSAGE',
      tooLong ? 'تتجاوز الرسالة الحد الأقصى المسموح.' : 'اكتب رسالة نصية صالحة أولاً.',
      422,
    );
  }
  const clientNonce = typeof body?.clientNonce === 'string' ? body.clientNonce.trim() : '';
  if (clientNonce.length < 8 || clientNonce.length > 128) {
    return errorResponse('INVALID_PRIVATE_MESSAGE_NONCE', 'معرّف إرسال الرسالة غير صالح.', 422);
  }

  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    const existing = await env.DB.prepare(
      `SELECT id, body, created_at FROM private_messages
       WHERE conversation_id = ? AND sender_id = ? AND client_nonce = ? LIMIT 1`
    ).bind(conversationId, user.userId, clientNonce).first<{ id: string; body: string; created_at: number }>();
    if (existing) {
      if (existing.body !== validation.text) {
        return errorResponse('PRIVATE_MESSAGE_IDEMPOTENCY_CONFLICT', '???? ??????? ????? ????? ??????? ?????? ?????.', 409);
      }
      return jsonResponse({ success: true, message: { ...existing, conversation_id: conversationId, sender_id: user.userId }, duplicate: true });
    }

    if (await isBlockedEitherDirection(user.userId, conversation.peer_user_id, env)) {
      return errorResponse('PRIVATE_CHAT_BLOCKED', '?? ???? ????? ????? ????? ?? ??? ????????.', 403);
    }
    if (!await hasActiveSharedGroup(user.userId, conversation.peer_user_id, env)) {
      return errorResponse('PRIVATE_CHAT_NOT_AVAILABLE', '?? ???? ????? ????? ????? ??? ????? ?????? ?????? ????.', 403);
    }

    const now = Date.now();
    // Fast-path rejection improves the common case; migration 0042 installs a
    // SQLite trigger so concurrent requests cannot exceed the rolling limit.
    const rate = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM private_message_rate_events WHERE user_id = ? AND created_at > ?"
    ).bind(user.userId, now - 60_000).first<{ count: number }>();
    if ((rate?.count || 0) >= PRIVATE_MESSAGE_RATE_LIMIT_PER_MINUTE) {
      return errorResponse('PRIVATE_MESSAGE_RATE_LIMITED', 'Private message rate limit reached. Please retry shortly.', 429);
    }

    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_MESSAGE_WRITE_UNAVAILABLE', 'لا يمكن حفظ الرسالة وإيصالها بصورة ذرية حالياً.', 503);
    }
    const messageId = crypto.randomUUID();
    const notificationAllowedByQuietHours = await allowsPrivateMessageNotification(conversation.peer_user_id, now, env);
    await env.DB.batch([
      env.DB.prepare("DELETE FROM private_message_rate_events WHERE user_id = ? AND created_at <= ?")
        .bind(user.userId, now - 60_000),
      // The trigger and this reservation share the same D1 batch as message
      // persistence; any limit error rolls the whole batch back.
      env.DB.prepare("INSERT INTO private_message_rate_events (user_id, message_id, created_at) VALUES (?, ?, ?)")
        .bind(user.userId, messageId, now),
      env.DB.prepare(
        "INSERT INTO private_messages (id, conversation_id, sender_id, body, client_nonce, created_at) VALUES (?, ?, ?, ?, ?, ?)"
      ).bind(messageId, conversationId, user.userId, validation.text, clientNonce, now),
      env.DB.prepare("INSERT INTO private_message_receipts (message_id, user_id) VALUES (?, ?)")
        .bind(messageId, conversation.peer_user_id),
      env.DB.prepare("UPDATE private_conversations SET last_message_at = ?, updated_at = ? WHERE id = ?")
        .bind(now, now, conversationId),
      // Generic inbox notification only: never copy private message content into it.
      // The account-wide notification toggle and per-conversation mute/archive state
      // are checked inside the same write batch as the message itself.
      env.DB.prepare(
        "INSERT INTO user_notifications " +
        "(id, user_id, type, title, body, related_id, created_at) " +
        "SELECT ?, ?, 'PRIVATE_MESSAGE', 'PRIVATE_MESSAGE', 'PRIVATE_MESSAGE', ?, ? " +
        "WHERE EXISTS (" +
        "SELECT 1 FROM private_conversation_settings " +
        "WHERE conversation_id = ? AND user_id = ? AND notifications_enabled = 1 " +
        "AND archived_at IS NULL AND (muted_until IS NULL OR muted_until <= ?)) " +
        "AND COALESCE((SELECT notifications_enabled FROM chat_user_settings WHERE user_id = ?), 1) = 1 " +
        "AND ? = 1 " +
        "ON CONFLICT(user_id, related_id) WHERE type = 'PRIVATE_MESSAGE' AND read_at IS NULL " +
        "AND archived_at IS NULL AND related_id IS NOT NULL DO UPDATE SET created_at = excluded.created_at"
      ).bind(
        crypto.randomUUID(), conversation.peer_user_id, conversationId, now,
        conversationId, conversation.peer_user_id, now, conversation.peer_user_id,
        notificationAllowedByQuietHours ? 1 : 0,
      ),
    ]);
    const saved = await env.DB.prepare(
      `SELECT id, conversation_id, sender_id, body, client_nonce, created_at, edited_at, deleted_at
       FROM private_messages WHERE id = ? AND sender_id = ? LIMIT 1`
    ).bind(messageId, user.userId).first<PrivateMessageRow>();
    if (!saved) return errorResponse('PRIVATE_MESSAGE_NOT_CONFIRMED', 'لم يؤكد الخادم حفظ الرسالة الخاصة.', 503);
    return jsonResponse({ success: true, message: saved }, 201);
  } catch (error) {
    if (error instanceof Error && error.message.includes('PRIVATE_MESSAGE_RATE_LIMITED')) {
      return errorResponse('PRIVATE_MESSAGE_RATE_LIMITED', 'Private message rate limit reached. Please retry shortly.', 429);
    }
    console.error('Private message send failed:', error);
    return errorResponse('PRIVATE_MESSAGE_SEND_FAILED', 'تعذر إرسال الرسالة الخاصة حالياً.', 503);
  }
}

export async function handleMarkPrivateMessageDelivered(
  messageId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  if (!messageId.trim()) return errorResponse('INVALID_PRIVATE_MESSAGE_ID', '????? ??????? ??? ????.', 422);
  try {
    const message = await env.DB.prepare(
      `SELECT m.id, m.sender_id
       FROM private_messages m
       INNER JOIN private_conversations c ON c.id = m.conversation_id
       WHERE m.id = ? AND (c.participant_a_id = ? OR c.participant_b_id = ?)
       LIMIT 1`
    ).bind(messageId, user.userId, user.userId).first<{ id: string; sender_id: string }>();
    if (!message) return errorResponse('PRIVATE_MESSAGE_NOT_FOUND', '??????? ??? ?????? ?? ???????? ??????.', 404);
    if (message.sender_id === user.userId) return errorResponse('INVALID_PRIVATE_DELIVERY_RECEIPT', '?? ???? ????? ????? ????? ??????? ?????.', 422);

    const receipt = await env.DB.prepare(
      `SELECT delivered_at FROM private_message_receipts WHERE message_id = ? AND user_id = ? LIMIT 1`
    ).bind(messageId, user.userId).first<{ delivered_at: number | null }>();
    if (!receipt) return errorResponse('PRIVATE_MESSAGE_RECEIPT_NOT_FOUND', '????? ??????? ??? ????? ???? ??????.', 404);
    const deliveredAt = receipt.delivered_at ?? Date.now();
    if (receipt.delivered_at == null) {
      const result = await env.DB.prepare(
        `UPDATE private_message_receipts SET delivered_at = ?
         WHERE message_id = ? AND user_id = ? AND delivered_at IS NULL`
      ).bind(deliveredAt, messageId, user.userId).run();
      if ((result.meta?.changes || 0) !== 1) {
        const refreshed = await env.DB.prepare(
          `SELECT delivered_at FROM private_message_receipts WHERE message_id = ? AND user_id = ? LIMIT 1`
        ).bind(messageId, user.userId).first<{ delivered_at: number | null }>();
        if (!refreshed?.delivered_at) return errorResponse('PRIVATE_DELIVERY_NOT_CONFIRMED', '?? ???? ?????? ???? ????? ???????.', 503);
        return jsonResponse({ success: true, deliveredAt: refreshed.delivered_at, duplicate: true });
      }
    }
    return jsonResponse({ success: true, deliveredAt, duplicate: receipt.delivered_at != null });
  } catch (error) {
    console.error('Private message delivery acknowledgement failed:', error);
    return errorResponse('PRIVATE_DELIVERY_FAILED', '???? ????? ???? ????? ??????? ??????.', 503);
  }
}

export async function handleMarkPrivateConversationRead(
  conversationId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_READ_STATE_UNAVAILABLE', 'لا يمكن تحديث حالة القراءة بصورة آمنة حالياً.', 503);
    }
    const now = Date.now();
    const results = await env.DB.batch([
      env.DB.prepare(
        `UPDATE private_message_receipts SET delivered_at = COALESCE(delivered_at, ?), read_at = ?
         WHERE user_id = ? AND read_at IS NULL
           AND message_id IN (SELECT id FROM private_messages WHERE conversation_id = ? AND sender_id <> ?)`
      ).bind(now, now, user.userId, conversationId, user.userId),
      env.DB.prepare(
        `UPDATE private_conversation_settings SET last_read_at = MAX(last_read_at, ?), updated_at = ?
         WHERE conversation_id = ? AND user_id = ?`
      ).bind(now, now, conversationId, user.userId),
      env.DB.prepare(
        `UPDATE user_notifications SET read_at = COALESCE(read_at, ?)
         WHERE user_id = ? AND type = 'PRIVATE_MESSAGE' AND related_id = ?
           AND archived_at IS NULL AND read_at IS NULL`
      ).bind(now, user.userId, conversationId),
    ]);
    const updated = results?.[0]?.meta?.changes ?? 0;
    return jsonResponse({ success: true, readAt: now, updatedReceipts: updated });
  } catch (error) {
    console.error('Private conversation read marker failed:', error);
    return errorResponse('PRIVATE_READ_STATE_FAILED', 'تعذر تحديث حالة قراءة المحادثة الخاصة.', 503);
  }
}

export async function handleUpdatePrivateConversationSettings(
  conversationId: string,
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const parsedBody = await readJsonObject(request);
  if (!parsedBody.ok) {
    return errorResponse(parsedBody.reason === 'TOO_LARGE' ? 'PRIVATE_CHAT_REQUEST_TOO_LARGE' : 'INVALID_REQUEST_BODY',
      parsedBody.reason === 'TOO_LARGE' ? '??? ??????? ???????? ?????? ???? ???????.' : '?????? ????????? ??? ?????.',
      parsedBody.reason === 'TOO_LARGE' ? 413 : 400);
  }
  const body = parsedBody.body;
  if (!['mutedUntil', 'clearMute', 'archived', 'notificationsEnabled'].some(key => Object.prototype.hasOwnProperty.call(body, key))) {
    return errorResponse('INVALID_PRIVATE_CHAT_SETTINGS', 'إعدادات المحادثة الخاصة غير صالحة.', 422);
  }
  const hasClearMute = Object.prototype.hasOwnProperty.call(body, 'clearMute');
  if (hasClearMute && typeof body.clearMute !== 'boolean') {
    return errorResponse('INVALID_PRIVATE_CHAT_MUTE', 'Invalid private chat mute command.', 422);
  }
  if (body.clearMute === true && Object.prototype.hasOwnProperty.call(body, 'mutedUntil')) {
    return errorResponse('INVALID_PRIVATE_CHAT_MUTE', 'Specify clearMute or mutedUntil, not both.', 422);
  }
  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    const current = await env.DB.prepare(
      `SELECT muted_until, archived_at, notifications_enabled
       FROM private_conversation_settings WHERE conversation_id = ? AND user_id = ? LIMIT 1`
    ).bind(conversationId, user.userId).first<PrivateConversationSettingsRow>();
    if (!current) return errorResponse('PRIVATE_CHAT_SETTINGS_NOT_FOUND', 'إعدادات المحادثة غير موجودة.', 404);

    const now = Date.now();
    let mutedUntil = current.muted_until;
    if (body.clearMute === true) mutedUntil = null;
    if (Object.prototype.hasOwnProperty.call(body, 'mutedUntil')) {
      const value = body.mutedUntil;
      if (value === null) mutedUntil = null;
      else if (typeof value === 'number' && Number.isSafeInteger(value) && value > now && value <= now + 365 * 24 * 60 * 60 * 1000) mutedUntil = value;
      else return errorResponse('INVALID_PRIVATE_CHAT_MUTE', 'وقت كتم المحادثة غير صالح.', 422);
    }
    let archivedAt = current.archived_at;
    if (Object.prototype.hasOwnProperty.call(body, 'archived')) {
      if (typeof body.archived !== 'boolean') return errorResponse('INVALID_PRIVATE_CHAT_ARCHIVE', 'قيمة أرشفة المحادثة غير صالحة.', 422);
      archivedAt = body.archived ? (archivedAt ?? now) : null;
    }
    let notificationsEnabled = current.notifications_enabled;
    if (Object.prototype.hasOwnProperty.call(body, 'notificationsEnabled')) {
      if (typeof body.notificationsEnabled !== 'boolean') return errorResponse('INVALID_PRIVATE_CHAT_NOTIFICATIONS', 'قيمة إشعارات المحادثة غير صالحة.', 422);
      notificationsEnabled = body.notificationsEnabled ? 1 : 0;
    }
    const result = await env.DB.prepare(
      `UPDATE private_conversation_settings
       SET muted_until = ?, archived_at = ?, notifications_enabled = ?, updated_at = ?
       WHERE conversation_id = ? AND user_id = ?`
    ).bind(mutedUntil, archivedAt, notificationsEnabled, now, conversationId, user.userId).run();
    if ((result.meta?.changes || 0) !== 1) return errorResponse('PRIVATE_CHAT_SETTINGS_NOT_SAVED', 'لم يؤكد الخادم حفظ إعدادات المحادثة.', 503);
    return jsonResponse({ success: true, settings: { mutedUntil, archivedAt, notificationsEnabled: notificationsEnabled === 1 } });
  } catch (error) {
    console.error('Private conversation settings update failed:', error);
    return errorResponse('PRIVATE_CHAT_SETTINGS_FAILED', 'تعذر تحديث إعدادات المحادثة الخاصة.', 503);
  }
}

export async function handleBlockPrivateUser(
  targetUserId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const target = targetUserId.trim();
  if (!target || target === user.userId) return errorResponse('INVALID_PRIVATE_BLOCK_TARGET', 'الحساب المحدد للحظر غير صالح.', 422);
  try {
    const permitted = await hasActiveSharedGroup(user.userId, target, env)
      || await hasExistingPrivateConversation(user.userId, target, env);
    if (!permitted) return errorResponse('PRIVATE_CHAT_NOT_AVAILABLE', 'لا يمكن تنفيذ الحظر على هذا الحساب.', 404);
    await env.DB.prepare(
      `INSERT OR IGNORE INTO private_user_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)`
    ).bind(user.userId, target, Date.now()).run();
    return jsonResponse({ success: true, blocked: true });
  } catch (error) {
    console.error('Private user block failed:', error);
    return errorResponse('PRIVATE_USER_BLOCK_FAILED', 'تعذر حظر الحساب حالياً.', 503);
  }
}

export async function handleUnblockPrivateUser(
  targetUserId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const target = targetUserId.trim();
  if (!target || target === user.userId) return errorResponse('INVALID_PRIVATE_BLOCK_TARGET', 'الحساب المحدد لإلغاء الحظر غير صالح.', 422);
  try {
    await env.DB.prepare(
      `DELETE FROM private_user_blocks WHERE blocker_id = ? AND blocked_id = ?`
    ).bind(user.userId, target).run();
    return jsonResponse({ success: true, blocked: false });
  } catch (error) {
    console.error('Private user unblock failed:', error);
    return errorResponse('PRIVATE_USER_UNBLOCK_FAILED', 'تعذر إلغاء حظر الحساب حالياً.', 503);
  }
}

export async function handleReportPrivateMessage(
  messageId: string,
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const parsedBody = await readJsonObject(request);
  if (!parsedBody.ok) {
    return errorResponse(parsedBody.reason === 'TOO_LARGE' ? 'PRIVATE_CHAT_REQUEST_TOO_LARGE' : 'INVALID_REQUEST_BODY',
      parsedBody.reason === 'TOO_LARGE' ? '??? ?????? ?????? ???? ???????.' : '?????? ?????? ??? ?????.',
      parsedBody.reason === 'TOO_LARGE' ? 413 : 400);
  }
  const body = parsedBody.body;
  if (!isPrivateChatReportReason(body.reasonCode)) {
    return errorResponse('INVALID_PRIVATE_MESSAGE_REPORT_REASON', 'سبب الإبلاغ غير مدعوم.', 422);
  }
  const details = typeof body.details === 'string' ? body.details.trim() : '';
  if (Array.from(details).length > 500) return errorResponse('PRIVATE_MESSAGE_REPORT_DETAILS_TOO_LONG', 'تفاصيل البلاغ تتجاوز الحد المسموح.', 422);
  if (!messageId.trim()) return errorResponse('INVALID_PRIVATE_MESSAGE_ID', 'معرّف الرسالة غير صالح.', 422);

  try {
    const message = await env.DB.prepare(
      `SELECT m.id, m.conversation_id, m.sender_id
       FROM private_messages m
       INNER JOIN private_conversations c ON c.id = m.conversation_id
       WHERE m.id = ? AND (c.participant_a_id = ? OR c.participant_b_id = ?)
       LIMIT 1`
    ).bind(messageId, user.userId, user.userId).first<{ id: string; conversation_id: string; sender_id: string }>();
    if (!message) return errorResponse('PRIVATE_MESSAGE_NOT_FOUND', 'الرسالة غير موجودة في محادثاتك الخاصة.', 404);
    if (message.sender_id === user.userId) return errorResponse('CANNOT_REPORT_OWN_PRIVATE_MESSAGE', 'لا يمكنك الإبلاغ عن رسالتك أنت.', 422);

    const existing = await env.DB.prepare(
      `SELECT id FROM private_message_reports WHERE message_id = ? AND reporter_id = ? LIMIT 1`
    ).bind(messageId, user.userId).first<{ id: string }>();
    if (existing) return jsonResponse({ success: true, reportId: existing.id, duplicate: true });

    const reportId = crypto.randomUUID();
    await env.DB.prepare(
      `INSERT OR IGNORE INTO private_message_reports
       (id, conversation_id, message_id, reporter_id, reason_code, details, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).bind(reportId, message.conversation_id, message.id, user.userId, body.reasonCode, details || null, Date.now()).run();
    const persisted = await env.DB.prepare(
      `SELECT id FROM private_message_reports WHERE message_id = ? AND reporter_id = ? LIMIT 1`
    ).bind(messageId, user.userId).first<{ id: string }>();
    if (!persisted) return errorResponse('PRIVATE_MESSAGE_REPORT_NOT_CONFIRMED', '?? ???? ?????? ??? ??????.', 503);
    return jsonResponse({ success: true, reportId: persisted.id, duplicate: persisted.id !== reportId }, persisted.id === reportId ? 201 : 200);
  } catch (error) {
    console.error('Private message report failed:', error);
    return errorResponse('PRIVATE_MESSAGE_REPORT_FAILED', 'تعذر حفظ بلاغ الرسالة الخاصة حالياً.', 503);
  }
}

const PRIVATE_ATTACHMENT_MAX_BYTES = 1_800_000;
const PRIVATE_ATTACHMENT_MAX_REQUEST_BYTES = PRIVATE_ATTACHMENT_MAX_BYTES + 64_000;

async function readBoundedBinaryBody(
  body: ReadableStream<Uint8Array> | null,
  maxBytes: number,
): Promise<Uint8Array | null> {
  if (!body) return null;
  const reader = body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel();
        return null;
      }
      chunks.push(value);
    }
    const output = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      output.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return output;
  } catch {
    try { await reader.cancel(); } catch {}
    return null;
  } finally {
    try { reader.releaseLock(); } catch {}
  }
}
const PRIVATE_ATTACHMENT_MIME_TYPES = new Set([
  'image/jpeg', 'image/png', 'image/webp', 'image/gif', 'application/pdf',
]);

function detectPrivateAttachmentMime(buffer: ArrayBuffer): string | null {
  const bytes = new Uint8Array(buffer);
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'image/jpeg';
  if (bytes.length >= 8 &&
      bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47 &&
      bytes[4] === 0x0d && bytes[5] === 0x0a && bytes[6] === 0x1a && bytes[7] === 0x0a) return 'image/png';
  if (bytes.length >= 12 &&
      bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46 &&
      bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50) return 'image/webp';
  if (bytes.length >= 6 &&
      bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46 &&
      bytes[3] === 0x38 && (bytes[4] === 0x37 || bytes[4] === 0x39) && bytes[5] === 0x61) return 'image/gif';
  if (bytes.length >= 5 && bytes[0] === 0x25 && bytes[1] === 0x50 &&
      bytes[2] === 0x44 && bytes[3] === 0x46 && bytes[4] === 0x2d) return 'application/pdf';
  return null;
}

function sanitizePrivateAttachmentName(value: string): string {
  const clean = value.replace(/[\/\\\u0000-\u001f\u007f]/g, '_')
    .replace(/[<>:"|?*]/g, '_').trim().slice(0, 120);
  return clean || 'attachment';
}

export async function handleUploadPrivateChatAttachment(
  conversationId: string, user: UserContext, request: Request, env: Env,
): Promise<Response> {
  const contentLength = Number(request.headers.get('content-length') || 0);
  if (!Number.isFinite(contentLength) || contentLength > PRIVATE_ATTACHMENT_MAX_REQUEST_BYTES) {
    return errorResponse('PRIVATE_ATTACHMENT_TOO_LARGE', 'حجم المرفق أكبر من الحد المسموح (1.8 ميجابايت).', 413);
  }
  const contentType = request.headers.get('content-type') || '';
  if (!contentType.toLowerCase().includes('multipart/form-data')) {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT', 'يجب إرسال المرفق بصيغة multipart/form-data.', 415);
  }
  const boundedBody = await readBoundedBinaryBody(request.body, PRIVATE_ATTACHMENT_MAX_REQUEST_BYTES);
  if (!boundedBody) {
    return errorResponse('PRIVATE_ATTACHMENT_TOO_LARGE', 'حجم طلب المرفق أكبر من الحد المسموح.', 413);
  }
  let form: FormData;
  try {
    const headers = new Headers();
    headers.set('Content-Type', contentType);
    form = await new Request(request.url, { method: 'POST', headers, body: boundedBody }).formData();
  } catch {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT', 'تعذر قراءة ملف المرفق.', 400);
  }
  const filePart = form.get('file');
  if (!filePart || typeof filePart === 'string' || !('arrayBuffer' in filePart)) {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT', 'لم يتم إرفاق ملف صالح.', 422);
  }
  const file = filePart as File;
  if (file.size < 1 || file.size > PRIVATE_ATTACHMENT_MAX_BYTES) {
    return errorResponse('PRIVATE_ATTACHMENT_TOO_LARGE', 'يجب أن يكون حجم المرفق بين 1 بايت و1.8 ميجابايت.', 413);
  }
  const clientNonce = String(form.get('clientNonce') || '').trim();
  if (clientNonce.length < 8 || clientNonce.length > 128) {
    return errorResponse('INVALID_PRIVATE_MESSAGE_NONCE', 'معرّف إرسال الرسالة غير صالح.', 422);
  }
  const fileBuffer = await file.arrayBuffer();
  if (fileBuffer.byteLength !== file.size) {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT', 'تعذر قراءة محتوى الملف كاملاً.', 400);
  }
  const detectedMime = detectPrivateAttachmentMime(fileBuffer);
  const declaredMime = file.type.toLowerCase().split(';')[0].trim();
  if (!detectedMime || !PRIVATE_ATTACHMENT_MIME_TYPES.has(detectedMime) ||
      (declaredMime && declaredMime !== 'application/octet-stream' && declaredMime !== detectedMime)) {
    return errorResponse('UNSUPPORTED_PRIVATE_ATTACHMENT_TYPE', 'نوع الملف غير مدعوم أو لا يطابق محتواه.', 415);
  }
  const fileName = sanitizePrivateAttachmentName(file.name || 'attachment');
  const digest = await crypto.subtle.digest('SHA-256', fileBuffer);
  const checksum = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  const mediaId = crypto.randomUUID();
  const messageId = crypto.randomUUID();
  const attachmentId = crypto.randomUUID();
  const now = Date.now();
  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    const existing = await env.DB.prepare(
      `SELECT m.id, a.checksum FROM private_messages m
       LEFT JOIN private_chat_attachments a ON a.message_id = m.id AND a.deleted_at IS NULL
       WHERE m.conversation_id = ? AND m.sender_id = ? AND m.client_nonce = ? LIMIT 1`
    ).bind(conversationId, user.userId, clientNonce).first<{ id: string; checksum: string | null }>();
    if (existing) {
      if (existing.checksum !== checksum) {
        return errorResponse('PRIVATE_MESSAGE_IDEMPOTENCY_CONFLICT', 'أعيد استخدام معرّف الإرسال مع ملف مختلف.', 409);
      }
      const metadata = await env.DB.prepare(
        `SELECT id, file_name, mime_type, file_size FROM private_chat_attachments
         WHERE message_id = ? AND deleted_at IS NULL LIMIT 1`
      ).bind(existing.id).first<{ id: string; file_name: string; mime_type: string; file_size: number }>();
      if (!metadata) return errorResponse('PRIVATE_ATTACHMENT_RETRY_CONFLICT', 'الرسالة موجودة لكن المرفق غير مكتمل؛ أنشئ إرسالاً جديداً.', 409);
      return jsonResponse({
        success: true, duplicate: true,
        message: {
          id: existing.id, conversation_id: conversationId, sender_id: user.userId,
          body: 'Attachment', client_nonce: clientNonce, created_at: now,
          attachment_id: metadata.id, attachment_file_name: metadata.file_name,
          attachment_mime_type: metadata.mime_type, attachment_file_size: metadata.file_size,
        },
      });
    }
    if (await isBlockedEitherDirection(user.userId, conversation.peer_user_id, env)) {
      return errorResponse('PRIVATE_CHAT_BLOCKED', 'لا يمكن إرسال مرفقات إلى هذه المحادثة حالياً.', 403);
    }
    if (!await hasActiveSharedGroup(user.userId, conversation.peer_user_id, env)) {
      return errorResponse('PRIVATE_CHAT_NOT_AVAILABLE', 'لا يمكن إرسال مرفقات دون عضوية نشطة مشتركة.', 403);
    }
    const rate = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM private_message_rate_events WHERE user_id = ? AND created_at > ?"
    ).bind(user.userId, now - 60_000).first<{ count: number }>();
    if ((rate?.count || 0) >= PRIVATE_MESSAGE_RATE_LIMIT_PER_MINUTE) {
      return errorResponse('PRIVATE_MESSAGE_RATE_LIMITED', 'تم بلوغ حد إرسال الرسائل؛ حاول بعد قليل.', 429);
    }
    const notificationAllowedByQuietHours = await allowsPrivateMessageNotification(conversation.peer_user_id, now, env);
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_ATTACHMENT_WRITE_UNAVAILABLE', 'لا يمكن حفظ المرفق ذرياً حالياً.', 503);
    }
    const results = await env.DB.batch([
      env.DB.prepare("DELETE FROM private_message_rate_events WHERE user_id = ? AND created_at <= ?")
        .bind(user.userId, now - 60_000),
      env.DB.prepare("INSERT INTO private_message_rate_events (user_id, message_id, created_at) VALUES (?, ?, ?)")
        .bind(user.userId, messageId, now),
      env.DB.prepare(
        "INSERT INTO private_messages (id, conversation_id, sender_id, body, client_nonce, created_at) VALUES (?, ?, ?, 'Attachment', ?, ?)"
      ).bind(messageId, conversationId, user.userId, clientNonce, now),
      env.DB.prepare("INSERT INTO private_message_receipts (message_id, user_id) VALUES (?, ?)")
        .bind(messageId, conversation.peer_user_id),
      env.DB.prepare(
        "INSERT INTO media_blobs (id, mime_type, data, file_size, checksum, uploaded_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).bind(mediaId, detectedMime, fileBuffer, fileBuffer.byteLength, checksum, user.userId, now),
      env.DB.prepare(
        `INSERT INTO private_chat_attachments
         (id, conversation_id, message_id, media_id, uploader_id, file_name, mime_type, file_size, checksum, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(attachmentId, conversationId, messageId, mediaId, user.userId, fileName, detectedMime, fileBuffer.byteLength, checksum, now),
      env.DB.prepare("UPDATE private_conversations SET last_message_at = ?, updated_at = ? WHERE id = ?")
        .bind(now, now, conversationId),
      env.DB.prepare(
        "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) " +
        "SELECT ?, ?, 'PRIVATE_MESSAGE', 'PRIVATE_MESSAGE', 'PRIVATE_MESSAGE', ?, ? " +
        "WHERE EXISTS (SELECT 1 FROM private_conversation_settings " +
        "WHERE conversation_id = ? AND user_id = ? AND notifications_enabled = 1 " +
        "AND archived_at IS NULL AND (muted_until IS NULL OR muted_until <= ?)) " +
        "AND COALESCE((SELECT notifications_enabled FROM chat_user_settings WHERE user_id = ?), 1) = 1 " +
        "AND ? = 1 " +
        "ON CONFLICT(user_id, related_id) WHERE type = 'PRIVATE_MESSAGE' AND read_at IS NULL " +
        "AND archived_at IS NULL AND related_id IS NOT NULL DO UPDATE SET created_at = excluded.created_at"
      ).bind(crypto.randomUUID(), conversation.peer_user_id, conversationId, now,
        conversationId, conversation.peer_user_id, now, conversation.peer_user_id,
        notificationAllowedByQuietHours ? 1 : 0),
    ]);
    if (!results || results.length !== 8) {
      return errorResponse('PRIVATE_ATTACHMENT_NOT_CONFIRMED', 'لم يؤكد الخادم حفظ المرفق كاملاً.', 503);
    }
    return jsonResponse({
      success: true,
      message: {
        id: messageId, conversation_id: conversationId, sender_id: user.userId,
        body: 'Attachment', client_nonce: clientNonce, created_at: now,
        attachment_id: attachmentId, attachment_file_name: fileName,
        attachment_mime_type: detectedMime, attachment_file_size: fileBuffer.byteLength,
      },
    }, 201);
  } catch (error) {
    if (error instanceof Error && error.message.includes('PRIVATE_MESSAGE_RATE_LIMITED')) {
      return errorResponse('PRIVATE_MESSAGE_RATE_LIMITED', 'تم بلوغ حد إرسال الرسائل؛ حاول بعد قليل.', 429);
    }
    console.error('Private chat attachment upload failed:', error);
    return errorResponse('PRIVATE_ATTACHMENT_UPLOAD_FAILED', 'تعذر حفظ مرفق المحادثة الخاصة.', 503);
  }
}

export async function handleGetPrivateChatAttachment(
  attachmentId: string, user: UserContext, env: Env,
): Promise<Response> {
  const target = attachmentId.trim();
  if (!target || target.length > 128) {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT_ID', 'معرّف المرفق غير صالح.', 422);
  }
  try {
    const row = await env.DB.prepare(
      `SELECT a.file_name, a.mime_type, a.file_size, b.data
       FROM private_chat_attachments a
       INNER JOIN private_conversations c ON c.id = a.conversation_id
       INNER JOIN media_blobs b ON b.id = a.media_id
       WHERE a.id = ? AND a.deleted_at IS NULL
         AND (c.participant_a_id = ? OR c.participant_b_id = ?)
       LIMIT 1`
    ).bind(target, user.userId, user.userId).first<{
      file_name: string; mime_type: string; file_size: number;
      data: ArrayBuffer | Uint8Array | number[];
    }>();
    if (!row?.data) return errorResponse('PRIVATE_ATTACHMENT_NOT_FOUND', 'المرفق غير موجود أو لا تملك صلاحية الوصول إليه.', 404);
    const data = row.data instanceof ArrayBuffer || row.data instanceof Uint8Array
      ? row.data : new Uint8Array(row.data);
    if (data.byteLength !== row.file_size) {
      return errorResponse('PRIVATE_ATTACHMENT_CORRUPT', 'تعذر التحقق من سلامة المرفق المحفوظ.', 503);
    }
    const safeName = sanitizePrivateAttachmentName(row.file_name);
    return new Response(data, {
      status: 200,
      headers: {
        'Content-Type': row.mime_type,
        'Content-Length': String(row.file_size),
        'Content-Disposition': 'attachment; filename="' + safeName.replace(/"/g, '_') +
          "; filename*=UTF-8''" + encodeURIComponent(safeName),
        'Cache-Control': 'private, no-store',
        'X-Content-Type-Options': 'nosniff',
      },
    });
  } catch (error) {
    console.error('Private chat attachment download failed:', error);
    return errorResponse('PRIVATE_ATTACHMENT_DOWNLOAD_FAILED', 'تعذر تحميل مرفق المحادثة الخاصة.', 503);
  }
}

export async function handleSearchPrivateMessages(
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const params = new URL(request.url).searchParams;
  const query = (params.get('q') || '').normalize('NFKC').trim();
  const conversationId = (params.get('conversationId') || '').trim();
  const queryLength = Array.from(query).length;
  if (queryLength < 2 || queryLength > 80 || conversationId.length > 128) {
    return errorResponse('INVALID_PRIVATE_SEARCH', 'يجب أن يتراوح نص البحث بين حرفين و80 حرفاً.', 422);
  }
  const escaped = query.replace(/[\\%_]/g, value => '\\' + value);
  const pattern = '%' + escaped + '%';
  try {
    const bindings: unknown[] = [user.userId, user.userId, user.userId, pattern];
    if (conversationId) bindings.push(conversationId);
    bindings.push(50);
    const sql =
      "SELECT m.id, m.conversation_id, m.sender_id, m.body, m.created_at, peer.full_name AS peer_name " +
      "FROM private_messages m " +
      "INNER JOIN private_conversations c ON c.id = m.conversation_id " +
      "INNER JOIN users peer ON peer.id = CASE WHEN c.participant_a_id = ? THEN c.participant_b_id ELSE c.participant_a_id END " +
      "LEFT JOIN private_chat_attachments a ON a.message_id = m.id AND a.deleted_at IS NULL " +
      "WHERE (c.participant_a_id = ? OR c.participant_b_id = ?) " +
      "AND m.deleted_at IS NULL AND a.id IS NULL " +
      "AND m.body LIKE ? ESCAPE '\\' " +
      (conversationId ? "AND c.id = ? " : "") +
      "ORDER BY m.created_at DESC, m.id DESC LIMIT ?";
    const result = await env.DB.prepare(sql).bind(...bindings).all();
    return jsonResponse({ success: true, query, results: result.results || [] });
  } catch (error) {
    console.error('Private message search failed:', error);
    return errorResponse('PRIVATE_SEARCH_UNAVAILABLE', 'تعذر البحث في المحادثات الخاصة حالياً.', 503);
  }
}

export async function handleMarkPrivateConversationUnread(
  conversationId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  try {
    const conversation = await getConversationForParticipant(conversationId, user.userId, env);
    if (!conversation) return privateConversationNotFound();
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_READ_STATE_UNAVAILABLE', 'لا يمكن تحديث حالة القراءة بصورة آمنة حالياً.', 503);
    }
    const now = Date.now();
    const results = await env.DB.batch([
      env.DB.prepare(
        "UPDATE private_message_receipts SET read_at = NULL " +
        "WHERE user_id = ? AND read_at IS NOT NULL " +
        "AND message_id IN (SELECT id FROM private_messages WHERE conversation_id = ? AND sender_id <> ?)"
      ).bind(user.userId, conversationId, user.userId),
      env.DB.prepare(
        "UPDATE private_conversation_settings SET last_read_at = MIN(last_read_at, ?), updated_at = ? " +
        "WHERE conversation_id = ? AND user_id = ?"
      ).bind(now - 1, now, conversationId, user.userId),
      env.DB.prepare(
        "UPDATE user_notifications SET read_at = NULL " +
        "WHERE user_id = ? AND type = 'PRIVATE_MESSAGE' AND related_id = ? AND archived_at IS NULL"
      ).bind(user.userId, conversationId),
    ]);
    const updated = results?.[0]?.meta?.changes ?? 0;
    return jsonResponse({ success: true, markedUnread: true, updatedReceipts: updated });
  } catch (error) {
    console.error('Private conversation unread marker failed:', error);
    return errorResponse('PRIVATE_UNREAD_STATE_FAILED', 'تعذر وضع علامة غير مقروء على المحادثة.', 503);
  }
}

export async function handleDeletePrivateChatAttachment(
  attachmentId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const target = attachmentId.trim();
  if (!target || target.length > 128) {
    return errorResponse('INVALID_PRIVATE_ATTACHMENT_ID', 'معرّف المرفق غير صالح.', 422);
  }
  try {
    const attachment = await env.DB.prepare(
      `SELECT a.id, a.message_id, a.media_id, a.conversation_id
       FROM private_chat_attachments a
       INNER JOIN private_conversations c ON c.id = a.conversation_id
       INNER JOIN private_messages m ON m.id = a.message_id
       WHERE a.id = ? AND a.uploader_id = ? AND m.sender_id = ?
         AND a.deleted_at IS NULL AND m.deleted_at IS NULL
         AND (c.participant_a_id = ? OR c.participant_b_id = ?)
       LIMIT 1`
    ).bind(target, user.userId, user.userId, user.userId, user.userId).first<{
      id: string; message_id: string; media_id: string; conversation_id: string;
    }>();
    if (!attachment) {
      return errorResponse('PRIVATE_ATTACHMENT_NOT_FOUND', 'المرفق غير موجود أو لا تملك صلاحية حذفه.', 404);
    }
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('PRIVATE_ATTACHMENT_DELETE_UNAVAILABLE', 'لا يمكن حذف المرفق بصورة ذرية حالياً.', 503);
    }
    const now = Date.now();
    const results = await env.DB.batch([
      env.DB.prepare(
        `UPDATE private_messages
         SET deleted_at = ?, body = 'Message deleted', edited_at = NULL
         WHERE id = ? AND sender_id = ? AND deleted_at IS NULL`
      ).bind(now, attachment.message_id, user.userId),
      env.DB.prepare(
        `DELETE FROM private_chat_attachments
         WHERE id = ? AND uploader_id = ? AND message_id = ?`
      ).bind(target, user.userId, attachment.message_id),
      env.DB.prepare(
        `DELETE FROM media_blobs WHERE id = ? AND uploaded_by = ?`
      ).bind(attachment.media_id, user.userId),
    ]);
    const messageChanges = results?.[0]?.meta?.changes ?? 0;
    const attachmentChanges = results?.[1]?.meta?.changes ?? 0;
    const mediaChanges = results?.[2]?.meta?.changes ?? 0;
    if (messageChanges !== 1 || attachmentChanges !== 1 || mediaChanges !== 1) {
      return errorResponse('PRIVATE_ATTACHMENT_DELETE_NOT_CONFIRMED', 'لم يتم تأكيد حذف المرفق بالكامل.', 503);
    }
    return jsonResponse({ success: true, deleted: true, messageId: attachment.message_id });
  } catch (error) {
    console.error('Private chat attachment delete failed:', error);
    return errorResponse('PRIVATE_ATTACHMENT_DELETE_FAILED', 'تعذر حذف المرفق الخاص حالياً.', 503);
  }
}
