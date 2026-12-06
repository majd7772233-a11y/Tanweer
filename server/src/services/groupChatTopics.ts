import { Env, UserContext } from '../env';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { generateId } from '../lib/ids';
import { mapChatMessage } from '../lib/mappers';
import {
  consumeGroupChatActionRateLimit,
  getGroupChatSendPermission,
  getMessageReceiptStats,
  persistGroupChatMessageAndSnapshot,
  validateChatMessageText,
  validateGroupChatMentionSelection,
} from './chat';

const MAX_TOPIC_TITLE = 80;
const MIN_TOPIC_TITLE = 3;
const MAX_TOPIC_MESSAGES = 100;

export type GroupChatTopicTitleValidation =
  | { valid: true; title: string }
  | { valid: false; code: 'INVALID_TOPIC_TITLE' };

export function validateGroupChatTopicTitle(value: unknown): GroupChatTopicTitleValidation {
  const title = typeof value === 'string' ? value.trim().replace(/\s+/g, ' ') : '';
  return title.length >= MIN_TOPIC_TITLE && title.length <= MAX_TOPIC_TITLE
    ? { valid: true, title }
    : { valid: false, code: 'INVALID_TOPIC_TITLE' };
}

async function readObjectBody(request: Request): Promise<Record<string, unknown> | null> {
  try {
    const value: unknown = await request.json();
    return value && typeof value === 'object' && !Array.isArray(value)
      ? value as Record<string, unknown>
      : null;
  } catch {
    return null;
  }
}

async function requireWritableGroup(groupId: string, user: UserContext, env: Env): Promise<Response | null> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const permission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);
  return permission.allowed
    ? null
    : errorResponse('READ_ONLY_GROUP', 'This group is read-only for this account.', 403);
}

async function checkTopicRateLimit(groupId: string, userId: string, env: Env): Promise<Response | null> {
  const result = await consumeGroupChatActionRateLimit(groupId, userId, env);
  if (result === 'ALLOWED') return null;
  return result === 'LIMITED'
    ? errorResponse('RATE_LIMIT_EXCEEDED', 'Too many chat actions. Try again shortly.', 429)
    : errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'Chat rate limit could not be checked.', 503);
}

function mapTopic(row: any) {
  return {
    id: String(row.id),
    groupId: String(row.group_id),
    rootMessageId: String(row.root_message_id),
    title: String(row.title),
    createdBy: String(row.created_by),
    createdAt: Number(row.created_at),
    lastActivityAt: Number(row.last_activity_at),
    closedAt: row.closed_at == null ? null : Number(row.closed_at),
    messageCount: Number(row.message_count ?? 0),
    rootSenderName: String(row.root_sender_name ?? ''),
    rootText: String(row.root_text ?? ''),
  };
}

export async function handleGetGroupChatTopics(groupId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  try {
    const result = await env.DB.prepare(
      `SELECT t.id, t.group_id, t.root_message_id, t.title, t.created_by,
              t.created_at, t.last_activity_at, t.closed_at,
              root.sender_name AS root_sender_name, root.text AS root_text,
              (SELECT COUNT(*) FROM chat_messages cm
               WHERE cm.group_id = t.group_id AND cm.topic_id = t.id AND cm.deleted_at IS NULL) AS message_count
       FROM group_chat_topics t
       JOIN chat_messages root ON root.id = t.root_message_id AND root.group_id = t.group_id
       WHERE t.group_id = ? AND root.deleted_at IS NULL
       ORDER BY t.last_activity_at DESC, t.id DESC LIMIT 50`
    ).bind(groupId).all<any>();
    return jsonResponse({ success: true, topics: (result.results ?? []).map(mapTopic) });
  } catch (error) {
    console.error('[Group Chat Topics] list failed:', error);
    return errorResponse('TOPIC_LIST_UNAVAILABLE', 'Discussion topics could not be loaded.', 503);
  }
}

export async function handleCreateGroupChatTopic(groupId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const denied = await requireWritableGroup(groupId, user, env);
  if (denied) return denied;
  const rateError = await checkTopicRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const body = await readObjectBody(request);
  if (!body) return errorResponse('INVALID_INPUT', 'Invalid topic request.', 400);
  const titleValidation = validateGroupChatTopicTitle(body.title);
  if (!titleValidation.valid) return errorResponse(titleValidation.code, 'Topic title must contain 3 to 80 characters.', 400);
  const rootMessageId = typeof body.rootMessageId === 'string' ? body.rootMessageId.trim() : '';
  if (!rootMessageId || rootMessageId.length > 128) {
    return errorResponse('INVALID_TOPIC_ROOT', 'Choose a valid message in this group as the topic root.', 400);
  }
  const root = await env.DB.prepare(
    `SELECT id, sender_name, text FROM chat_messages
     WHERE id = ? AND group_id = ? AND topic_id IS NULL
       AND message_type = 'USER' AND deleted_at IS NULL LIMIT 1`
  ).bind(rootMessageId, groupId).first<{ id: string; sender_name: string; text: string }>();
  if (!root) return errorResponse('TOPIC_ROOT_NOT_FOUND', 'The selected root message is not available in this group timeline.', 404);

  const now = Date.now();
  const topicId = generateId('topic');
  try {
    await env.DB.prepare(
      `INSERT INTO group_chat_topics
         (id, group_id, root_message_id, title, created_by, created_at, last_activity_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).bind(topicId, groupId, rootMessageId, titleValidation.title, user.userId, now, now).run();
  } catch (error) {
    const existing = await env.DB.prepare(
      'SELECT id FROM group_chat_topics WHERE group_id = ? AND root_message_id = ? LIMIT 1'
    ).bind(groupId, rootMessageId).first<{ id: string }>().catch(() => null);
    if (existing) return errorResponse('TOPIC_ALREADY_EXISTS', 'A discussion topic already exists for this message.', 409);
    console.error('[Group Chat Topics] create failed:', error);
    return errorResponse('TOPIC_CREATE_FAILED', 'The discussion topic could not be created.', 503);
  }
  return jsonResponse({
    success: true,
    topic: {
      id: topicId,
      groupId,
      rootMessageId,
      title: titleValidation.title,
      createdBy: user.userId,
      createdAt: now,
      lastActivityAt: now,
      closedAt: null,
      messageCount: 0,
      rootSenderName: root.sender_name ?? '',
      rootText: root.text ?? '',
    },
  }, 201);
}

export async function handleGetGroupChatTopicMessages(
  groupId: string,
  topicId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  try {
    const topic = await env.DB.prepare(
      `SELECT t.id, t.group_id, t.root_message_id, t.title, t.created_by,
              t.created_at, t.last_activity_at, t.closed_at,
              root.sender_name AS root_sender_name, root.text AS root_text,
              (SELECT COUNT(*) FROM chat_messages cm
               WHERE cm.group_id = t.group_id AND cm.topic_id = t.id AND cm.deleted_at IS NULL) AS message_count
       FROM group_chat_topics t
       JOIN chat_messages root ON root.id = t.root_message_id AND root.group_id = t.group_id
       WHERE t.id = ? AND t.group_id = ? AND root.deleted_at IS NULL LIMIT 1`
    ).bind(topicId, groupId).first<any>();
    if (!topic) return errorResponse('TOPIC_NOT_FOUND', 'Discussion topic was not found in this group.', 404);
    const rows = await env.DB.prepare(
      `SELECT m.id, m.group_id, m.sender_id, m.sender_name, m.sender_grade_section, m.text,
              m.timestamp, m.reply_to_message_id, m.message_type, m.topic_id,
              m.edited_at, m.deleted_at, a.id AS attachment_id,
              a.file_name AS attachment_file_name, a.mime_type AS attachment_mime_type,
              a.file_size AS attachment_file_size, a.duration_ms AS attachment_duration_ms,
              p.id AS poll_id
       FROM (
         SELECT * FROM chat_messages
         WHERE group_id = ? AND topic_id = ? AND deleted_at IS NULL
         ORDER BY timestamp DESC, id DESC LIMIT ?
       ) m
       LEFT JOIN group_chat_attachments a ON a.message_id = m.id AND a.group_id = m.group_id
       LEFT JOIN group_chat_polls p ON p.message_id = m.id AND p.group_id = m.group_id
       ORDER BY m.timestamp ASC, m.id ASC`
    ).bind(groupId, topicId, MAX_TOPIC_MESSAGES).all<any>();
    const messages = await Promise.all((rows.results ?? []).map(async (row) => {
      const stats = row.sender_id === user.userId ? await getMessageReceiptStats(env, String(row.id)) : null;
      return mapChatMessage({
        ...row,
        delivery_status: stats?.status ?? 'SENT_TO_SERVER',
        recipient_count: stats?.recipientCount ?? 0,
        delivered_count: stats?.deliveredCount ?? 0,
        read_count: stats?.readCount ?? 0,
        read_receipt_eligible_count: stats?.readReceiptEligibleCount ?? 0,
      });
    }));
    return jsonResponse({ success: true, topic: mapTopic(topic), messages });
  } catch (error) {
    console.error('[Group Chat Topics] messages failed:', error);
    return errorResponse('TOPIC_MESSAGES_UNAVAILABLE', 'Topic messages could not be loaded.', 503);
  }
}

export async function handleSendGroupChatTopicMessage(
  groupId: string,
  topicId: string,
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const denied = await requireWritableGroup(groupId, user, env);
  if (denied) return denied;
  const body = await readObjectBody(request);
  if (!body) return errorResponse('INVALID_INPUT', 'Invalid topic message request.', 400);
  const validation = validateChatMessageText(body.text ?? body.messageText ?? body.message);
  if (!validation.valid) return errorResponse(validation.code, validation.message, 400);
  const topic = await env.DB.prepare(
    `SELECT id, root_message_id, closed_at FROM group_chat_topics
     WHERE id = ? AND group_id = ? LIMIT 1`
  ).bind(topicId, groupId).first<{ id: string; root_message_id: string; closed_at: number | null }>();
  if (!topic) return errorResponse('TOPIC_NOT_FOUND', 'Discussion topic was not found in this group.', 404);
  if (topic.closed_at != null) return errorResponse('TOPIC_CLOSED', 'This discussion topic is closed.', 409);
  const mentionValidation = await validateGroupChatMentionSelection(env, groupId, user.userId, validation.text, body.mentionUserIds);
  if (!mentionValidation.valid) return errorResponse(mentionValidation.code, mentionValidation.message, 400);

  const replyToMessageId = body.replyToMessageId == null ? null : body.replyToMessageId;
  if (replyToMessageId !== null) {
    if (typeof replyToMessageId !== 'string' || !replyToMessageId.trim() || replyToMessageId.length > 128) {
      return errorResponse('INVALID_REPLY_TARGET', 'Invalid topic reply target.', 400);
    }
    const parent = await env.DB.prepare(
      `SELECT id FROM chat_messages
       WHERE id = ? AND group_id = ? AND deleted_at IS NULL
         AND (topic_id = ? OR id = ?) LIMIT 1`
    ).bind(replyToMessageId, groupId, topicId, topic.root_message_id).first<{ id: string }>();
    if (!parent) return errorResponse('REPLY_TARGET_NOT_FOUND', 'Reply target is not part of this topic.', 404);
  }
  const rateError = await checkTopicRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const messageId = typeof body.id === 'string' && body.id.trim() ? body.id.trim() : generateId('msg');
  if (messageId.length > 128) return errorResponse('INVALID_MESSAGE_ID', 'Invalid message ID.', 400);
  const now = Date.now();
  const senderGradeSection = user.role.toUpperCase() === 'ADMIN'
    ? 'School administration'
    : `${user.gradeId} — ${user.sectionId}`;
  try {
    const persistence = await persistGroupChatMessageAndSnapshot(env, {
      id: messageId,
      groupId,
      senderId: user.userId,
      senderName: user.fullName,
      senderGradeSection,
      text: validation.text,
      timestamp: now,
      replyToMessageId: typeof replyToMessageId === 'string' ? replyToMessageId : null,
      mentionUserIds: mentionValidation.userIds,
      topicId,
    });
    if (persistence.conflict) {
      const currentTopic = await env.DB.prepare(
        'SELECT closed_at FROM group_chat_topics WHERE id = ? AND group_id = ? LIMIT 1'
      ).bind(topicId, groupId).first<{ closed_at: number | null }>().catch(() => null);
      if (!currentTopic) return errorResponse('TOPIC_NOT_FOUND', 'Discussion topic no longer exists.', 404);
      if (currentTopic.closed_at != null) return errorResponse('TOPIC_CLOSED', 'This discussion topic was closed before the message could be saved.', 409);
      return errorResponse('MESSAGE_ID_CONFLICT', 'Message ID is already used by a different message.', 409);
    }
    const stats = persistence.receiptStats;
    const message = {
      id: messageId,
      groupId,
      topicId,
      senderId: user.userId,
      senderName: user.fullName,
      senderGradeSection,
      text: validation.text,
      timestamp: persistence.timestamp,
      replyToMessageId: typeof replyToMessageId === 'string' ? replyToMessageId : null,
      mentionUserIds: mentionValidation.userIds,
      messageType: 'USER',
      status: stats.status,
      recipientCount: stats.recipientCount,
      deliveredCount: stats.deliveredCount,
      readCount: stats.readCount,
      readReceiptEligibleCount: stats.readReceiptEligibleCount,
      editedAt: null,
      deletedAt: null,
      reactions: [],
    };
    if (persistence.wasInserted) {
      try {
        const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
        await stub.fetch(new Request('http://internal/broadcast', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ type: 'chat_message', ...message }),
        }));
      } catch {
        // D1 is authoritative; the topic message is recovered by its history endpoint.
      }
    }
    return jsonResponse({ success: true, message });
  } catch (error) {
    console.error('[Group Chat Topics] send failed:', error);
    return errorResponse('TOPIC_MESSAGE_SEND_FAILED', 'The topic message could not be saved.', 503);
  }
}

export async function handleCloseGroupChatTopic(
  groupId: string,
  topicId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const rateError = await checkTopicRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const row = await env.DB.prepare(
    `SELECT t.created_by, gm.role AS member_role
     FROM group_chat_topics t
     JOIN group_members gm ON gm.group_id = t.group_id AND gm.user_id = ? AND gm.status = 'ACTIVE'
     WHERE t.id = ? AND t.group_id = ?`
  ).bind(user.userId, topicId, groupId).first<{ created_by: string; member_role: string }>();
  if (!row) return errorResponse('TOPIC_NOT_FOUND', 'Discussion topic was not found in this group.', 404);
  const privileged = ['TEACHER', 'ADMIN', 'MODERATOR'].includes(String(row.member_role).toUpperCase()) ||
    ['TEACHER', 'ADMIN', 'SYSTEM_OWNER'].includes(user.role.toUpperCase());
  if (row.created_by !== user.userId && !privileged) {
    return errorResponse('TOPIC_CLOSE_FORBIDDEN', 'Only the topic creator or group moderators can close it.', 403);
  }
  const now = Date.now();
  try {
    await env.DB.prepare(
      'UPDATE group_chat_topics SET closed_at = COALESCE(closed_at, ?) WHERE id = ? AND group_id = ?'
    ).bind(now, topicId, groupId).run();
    return jsonResponse({ success: true, topicId, closedAt: now });
  } catch (error) {
    console.error('[Group Chat Topics] close failed:', error);
    return errorResponse('TOPIC_CLOSE_FAILED', 'The discussion topic could not be closed.', 503);
  }
}