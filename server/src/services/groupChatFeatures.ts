import { Env, UserContext } from '../env';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { generateId } from '../lib/ids';
import { mapChatMessage } from '../lib/mappers';
import { getGroupChatSendPermission, getMessageReceiptStats } from './chat';

const MAX_POLL_OPTIONS = 6;
const MAX_POLL_QUESTION = 180;
const MAX_POLL_OPTION = 80;
const MAX_POLL_CLOSE_WINDOW_MS = 30 * 24 * 60 * 60 * 1000;
export type GroupChatPollDraftValidation =
  | { valid: true; question: string; options: string[]; allowMultiple: boolean; hideVoters: boolean; closesAt: number | null }
  | { valid: false; code: 'INVALID_POLL' | 'DUPLICATE_POLL_OPTIONS' | 'INVALID_POLL_CLOSE_TIME' };

export function validateGroupChatPollDraft(body: Record<string, unknown>, now = Date.now()): GroupChatPollDraftValidation {
  const question = typeof body.question === 'string' ? body.question.trim() : '';
  const rawOptions = Array.isArray(body.options) ? body.options : [];
  const options = rawOptions.map((value) => typeof value === 'string' ? value.trim() : '');
  if (!question || question.length > MAX_POLL_QUESTION || options.length < 2 || options.length > MAX_POLL_OPTIONS ||
      options.some((option) => !option || option.length > MAX_POLL_OPTION)) return { valid: false, code: 'INVALID_POLL' };
  if (new Set(options.map((option) => option.toLocaleLowerCase())).size !== options.length) return { valid: false, code: 'DUPLICATE_POLL_OPTIONS' };
  const closesAt = body.closesAt == null ? null : Number(body.closesAt);
  if (closesAt != null && (!Number.isFinite(closesAt) || closesAt <= now || closesAt > now + MAX_POLL_CLOSE_WINDOW_MS)) return { valid: false, code: 'INVALID_POLL_CLOSE_TIME' };
  return { valid: true, question, options, allowMultiple: body.allowMultiple === true, hideVoters: body.hideVoters === true, closesAt };
}

export type GroupChatPollVoteValidation =
  | { valid: true; optionIds: string[] }
  | { valid: false; code: 'INVALID_POLL_VOTE' | 'SINGLE_CHOICE_POLL' | 'INVALID_POLL_OPTION' };
export type GroupChatPollVoteErrorCode = Extract<GroupChatPollVoteValidation, { valid: false }>['code'];

export function validateGroupChatPollVoteSelection(rawOptionIds: unknown, allowMultiple: boolean, validOptionIds: ReadonlySet<string>): GroupChatPollVoteValidation {
  if (!Array.isArray(rawOptionIds)) return { valid: false, code: 'INVALID_POLL_VOTE' };
  const optionIds = rawOptionIds.map((value) => typeof value === 'string' ? value.trim() : '');
  if (optionIds.length > MAX_POLL_OPTIONS || optionIds.some((id) => !id) || new Set(optionIds).size !== optionIds.length) return { valid: false, code: 'INVALID_POLL_VOTE' };
  if (!allowMultiple && optionIds.length !== 1) return { valid: false, code: 'SINGLE_CHOICE_POLL' };
  if (optionIds.some((id) => !validOptionIds.has(id))) return { valid: false, code: 'INVALID_POLL_OPTION' };
  return { valid: true, optionIds };
}

async function checkGroupActionRateLimit(groupId: string, userId: string, env: Env): Promise<Response | null> {
  try {
    const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
    const response = await stub.fetch(new Request('http://internal/rate-limit', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ userId }),
    }));
    if (response.status === 429) return errorResponse('RATE_LIMIT_EXCEEDED', 'Too many chat actions. Try again shortly.', 429);
    if (!response.ok) return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'Chat rate limit could not be checked.', 503);
    const body = await response.json() as { allowed?: boolean };
    return body.allowed === true ? null : errorResponse('RATE_LIMIT_EXCEEDED', 'Too many chat actions. Try again shortly.', 429);
  } catch {
    return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'Chat rate limit could not be checked.', 503);
  }
}

async function readObjectBody(request: Request): Promise<Record<string, unknown> | null> {
  try {
    const value: unknown = await request.json();
    return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : null;
  } catch {
    return null;
  }
}

async function requireWritableGroup(groupId: string, user: UserContext, env: Env): Promise<Response | null> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const permission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);
  if (!permission.allowed) return errorResponse('READ_ONLY_GROUP', 'This group is read-only for this account.', 403);
  return null;
}

export async function handleGetGroupChatPolls(groupId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  try {
    const pollRows = await env.DB.prepare(
      `SELECT p.id, p.group_id, p.message_id, p.question, p.allow_multiple, p.hide_voters,
              p.closes_at, p.closed_at, p.created_by, p.created_at, m.sender_name
       FROM group_chat_polls p JOIN chat_messages m ON m.id = p.message_id
       WHERE p.group_id = ? AND m.deleted_at IS NULL
       ORDER BY p.created_at DESC LIMIT 50`
    ).bind(groupId).all<any>();
    const polls = pollRows.results ?? [];
    if (polls.length === 0) return jsonResponse({ success: true, polls: [] });

    const pollIds = polls.map((poll) => String(poll.id));
    const placeholders = pollIds.map(() => '?').join(', ');
    const optionRows = await env.DB.prepare(
      `SELECT o.id, o.poll_id, o.option_text, o.position,
              COUNT(v.user_id) AS vote_count,
              MAX(CASE WHEN v.user_id = ? THEN 1 ELSE 0 END) AS voted_by_me
       FROM group_chat_poll_options o
       LEFT JOIN group_chat_poll_votes v ON v.poll_id = o.poll_id AND v.option_id = o.id
       WHERE o.poll_id IN (${placeholders})
       GROUP BY o.id, o.poll_id, o.option_text, o.position
       ORDER BY o.poll_id ASC, o.position ASC`
    ).bind(user.userId, ...pollIds).all<any>();

    const visibleVoterRows = await env.DB.prepare(
      `WITH ranked_voters AS (
         SELECT v.poll_id, v.option_id, v.user_id, u.full_name, v.created_at,
                ROW_NUMBER() OVER (PARTITION BY v.poll_id, v.option_id ORDER BY v.created_at ASC, v.user_id ASC) AS voter_rank
         FROM group_chat_poll_votes v
         JOIN group_chat_polls p ON p.id = v.poll_id AND p.hide_voters = 0
         JOIN users u ON u.id = v.user_id
         WHERE v.poll_id IN (${placeholders})
       )
       SELECT poll_id, option_id, user_id, full_name
       FROM ranked_voters WHERE voter_rank <= 30
       ORDER BY poll_id ASC, option_id ASC, voter_rank ASC`
    ).bind(...pollIds).all<any>();

    const votersByOption = new Map<string, Array<{ userId: string; fullName: string }>>();
    for (const row of visibleVoterRows.results ?? []) {
      const key = String(row.poll_id) + ':' + String(row.option_id);
      const current = votersByOption.get(key) ?? [];
      current.push({ userId: String(row.user_id), fullName: String(row.full_name) });
      votersByOption.set(key, current);
    }
    const optionsByPoll = new Map<string, any[]>();
    for (const row of optionRows.results ?? []) {
      const pollId = String(row.poll_id);
      const key = pollId + ':' + String(row.id);
      const list = optionsByPoll.get(pollId) ?? [];
      list.push({
        id: String(row.id),
        text: String(row.option_text),
        position: Number(row.position),
        voteCount: Number(row.vote_count ?? 0),
        votedByMe: Number(row.voted_by_me ?? 0) === 1,
        voters: votersByOption.get(key) ?? [],
      });
      optionsByPoll.set(pollId, list);
    }

    const now = Date.now();
    const result = polls.map((poll) => {
      const id = String(poll.id);
      const items = optionsByPoll.get(id) ?? [];
      const closed = poll.closed_at != null || (poll.closes_at != null && Number(poll.closes_at) <= now);
      return {
        id,
        groupId: String(poll.group_id),
        messageId: String(poll.message_id),
        question: String(poll.question),
        allowMultiple: Boolean(poll.allow_multiple),
        hideVoters: Boolean(poll.hide_voters),
        closesAt: poll.closes_at == null ? null : Number(poll.closes_at),
        closedAt: poll.closed_at == null ? null : Number(poll.closed_at),
        createdBy: String(poll.created_by),
        createdAt: Number(poll.created_at),
        senderName: String(poll.sender_name ?? ''),
        isClosed: closed,
        totalVotes: items.reduce((sum, option) => sum + option.voteCount, 0),
        options: items,
      };
    });
    return jsonResponse({ success: true, polls: result });
  } catch (error) {
    console.error('[Group Chat Polls] list failed:', error);
    return errorResponse('POLL_LIST_UNAVAILABLE', 'Polls could not be loaded.', 503);
  }
}
export async function handleCreateGroupChatPoll(groupId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const denied = await requireWritableGroup(groupId, user, env);
  if (denied) return denied;
  const rateError = await checkGroupActionRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const body = await readObjectBody(request);
  if (!body) return errorResponse('INVALID_INPUT', 'Invalid poll request.', 400);
  const validation = validateGroupChatPollDraft(body);
  if (!validation.valid) {
    if (validation.code === 'DUPLICATE_POLL_OPTIONS') return errorResponse(validation.code, 'Poll options must be unique.', 400);
    if (validation.code === 'INVALID_POLL_CLOSE_TIME') return errorResponse(validation.code, 'Poll close time must be in the next 30 days.', 400);
    return errorResponse(validation.code, 'A poll needs a question and between two and six short options.', 400);
  }
  const { question, options, allowMultiple, hideVoters, closesAt: closesAtValue } = validation;
  const now = Date.now();
  const pollId = generateId('poll');
  const messageId = generateId('msg');
  const messageGrade = user.role.toUpperCase() === 'ADMIN' ? 'School administration' : `${user.gradeId} — ${user.sectionId}`;
  const statements = [
    env.DB.prepare(
      `INSERT INTO chat_messages
       (id, group_id, sender_id, sender_name, sender_grade_section, text, timestamp, reply_to_message_id, message_type)
       VALUES (?, ?, ?, ?, ?, ?, ?, NULL, 'POLL')`
    ).bind(messageId, groupId, user.userId, user.fullName, messageGrade, question, now),
    env.DB.prepare(
      `INSERT INTO chat_message_recipients (message_id, user_id, device_id, read_receipts_enabled)
       SELECT ?, gm.user_id, COALESCE(d.device_id, 'account:' || gm.user_id), COALESCE(s.read_receipts_enabled, 1)
       FROM group_members gm
       LEFT JOIN devices d ON d.user_id = gm.user_id
         AND EXISTS (SELECT 1 FROM sessions ss WHERE ss.user_id = d.user_id AND ss.device_id = d.device_id AND ss.expires_at > ?)
       LEFT JOIN chat_user_settings s ON s.user_id = gm.user_id
       WHERE gm.group_id = ? AND gm.status = 'ACTIVE' AND gm.user_id != ?`
    ).bind(messageId, now, groupId, user.userId),
    env.DB.prepare('UPDATE chat_messages SET recipients_snapshotted_at = ? WHERE id = ? AND group_id = ?').bind(now, messageId, groupId),
    env.DB.prepare(
      `INSERT INTO group_chat_polls (id, group_id, message_id, question, allow_multiple, hide_voters, closes_at, created_by, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(pollId, groupId, messageId, question, allowMultiple ? 1 : 0, hideVoters ? 1 : 0, closesAtValue, user.userId, now),
    ...options.map((option, position) => env.DB.prepare(
      'INSERT INTO group_chat_poll_options (id, poll_id, position, option_text) VALUES (?, ?, ?, ?)'
    ).bind(generateId('opt'), pollId, position, option)),
  ];
  try {
    await env.DB.batch(statements);
  } catch (error) {
    console.error('[Group Chat Polls] create failed:', error);
    return errorResponse('POLL_CREATE_FAILED', 'The poll could not be saved.', 503);
  }
  const receiptStats = await getMessageReceiptStats(env, messageId);
  const pollMessage = {
    id: messageId, groupId, senderId: user.userId, senderName: user.fullName,
    senderGradeSection: messageGrade, text: question, timestamp: now, replyToMessageId: null,
    messageType: 'POLL', pollId, status: receiptStats.status,
    recipientCount: receiptStats.recipientCount, deliveredCount: receiptStats.deliveredCount,
    readCount: receiptStats.readCount, readReceiptEligibleCount: receiptStats.readReceiptEligibleCount,
    editedAt: null, deletedAt: null, reactions: [],
  };
  try {
    const stub = env.CHAT.get(env.CHAT.idFromName(groupId));
    await stub.fetch(new Request('http://internal/broadcast', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'chat_message', ...pollMessage }),
    }));
  } catch {
    // D1 remains authoritative; clients will pick up the poll from the history endpoint.
  }
  return jsonResponse({ success: true, pollId, message: pollMessage }, 201);
}

export async function handleVoteGroupChatPoll(groupId: string, pollId: string, user: UserContext, request: Request, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const rateError = await checkGroupActionRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const body = await readObjectBody(request);
  const rawOptionIds = Array.isArray(body?.optionIds) ? body.optionIds : body?.optionId != null ? [body.optionId] : null;
  if (rawOptionIds == null || rawOptionIds.length > MAX_POLL_OPTIONS) {
    return errorResponse('INVALID_POLL_VOTE', 'Select one or more valid poll options.', 400);
  }
  const normalizedIds = rawOptionIds.map((value) => typeof value === 'string' ? value.trim() : '');
  if (normalizedIds.some((id) => !id) || new Set(normalizedIds).size !== normalizedIds.length) {
    return errorResponse('INVALID_POLL_VOTE', 'The poll selection is invalid.', 400);
  }

  const poll = await env.DB.prepare(
    'SELECT id, allow_multiple, closes_at, closed_at FROM group_chat_polls WHERE id = ? AND group_id = ?'
  ).bind(pollId, groupId).first<{ id: string; allow_multiple: number; closes_at: number | null; closed_at: number | null }>();
  if (!poll) return errorResponse('POLL_NOT_FOUND', 'Poll was not found in this group.', 404);
  if (poll.closed_at != null || (poll.closes_at != null && poll.closes_at <= Date.now())) {
    return errorResponse('POLL_CLOSED', 'This poll is closed.', 409);
  }

  const validRows = normalizedIds.length > 0
    ? await env.DB.prepare(
        `SELECT id FROM group_chat_poll_options WHERE poll_id = ? AND id IN (${normalizedIds.map(() => '?').join(', ')})`
      ).bind(pollId, ...normalizedIds).all<{ id: string }>()
    : { results: [] as Array<{ id: string }> };
  const validation = validateGroupChatPollVoteSelection(
    rawOptionIds,
    Boolean(poll.allow_multiple),
    new Set((validRows.results ?? []).map((row) => String(row.id)))
  );
  if (!validation.valid) {
    const messages: Record<GroupChatPollVoteErrorCode, string> = {
      INVALID_POLL_VOTE: 'Select one or more valid poll options.',
      SINGLE_CHOICE_POLL: 'This poll accepts one option only.',
      INVALID_POLL_OPTION: 'An option does not belong to this poll.',
    };
    return errorResponse(validation.code, messages[validation.code], 400);
  }

  const now = Date.now();
  const openPredicate = `EXISTS (
    SELECT 1 FROM group_chat_polls p
    WHERE p.id = ? AND p.group_id = ? AND p.closed_at IS NULL
      AND (p.closes_at IS NULL OR p.closes_at > ?)
  )`;
  const statements = [env.DB.prepare(
    `DELETE FROM group_chat_poll_votes WHERE poll_id = ? AND user_id = ? AND ${openPredicate}`
  ).bind(pollId, user.userId, pollId, groupId, now)];
  for (const optionId of validation.optionIds) {
    statements.push(env.DB.prepare(
      `INSERT OR IGNORE INTO group_chat_poll_votes (poll_id, option_id, user_id, created_at)
       SELECT ?, ?, ?, ? WHERE ${openPredicate}`
    ).bind(pollId, optionId, user.userId, now, pollId, groupId, now));
  }
  try {
    await env.DB.batch(statements);
    const current = await env.DB.prepare(
      'SELECT closed_at, closes_at FROM group_chat_polls WHERE id = ? AND group_id = ?'
    ).bind(pollId, groupId).first<{ closed_at: number | null; closes_at: number | null }>();
    if (!current || current.closed_at != null || (current.closes_at != null && current.closes_at <= Date.now())) {
      return errorResponse('POLL_CLOSED', 'This poll is closed.', 409);
    }
    return jsonResponse({ success: true, pollId, selectedOptionIds: validation.optionIds, updatedAt: now });
  } catch (error) {
    console.error('[Group Chat Polls] vote failed:', error);
    return errorResponse('POLL_VOTE_FAILED', 'Your vote could not be saved.', 503);
  }
}
export async function handleCloseGroupChatPoll(groupId: string, pollId: string, user: UserContext, env: Env): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const rateError = await checkGroupActionRateLimit(groupId, user.userId, env);
  if (rateError) return rateError;
  const row = await env.DB.prepare(
    `SELECT p.created_by, gm.role AS member_role
     FROM group_chat_polls p JOIN group_members gm ON gm.group_id = p.group_id AND gm.user_id = ? AND gm.status = 'ACTIVE'
     WHERE p.id = ? AND p.group_id = ?`
  ).bind(user.userId, pollId, groupId).first<{ created_by: string; member_role: string }>();
  if (!row) return errorResponse('POLL_NOT_FOUND', 'Poll was not found in this group.', 404);
  const privileged = ['TEACHER', 'ADMIN', 'MODERATOR'].includes(String(row.member_role).toUpperCase()) ||
    ['TEACHER', 'ADMIN', 'SYSTEM_OWNER'].includes(user.role.toUpperCase());
  if (row.created_by !== user.userId && !privileged) {
    return errorResponse('POLL_CLOSE_FORBIDDEN', 'Only the poll creator or group moderators can close it.', 403);
  }
  const now = Date.now();
  try {
    await env.DB.prepare(
      'UPDATE group_chat_polls SET closed_at = COALESCE(closed_at, ?) WHERE id = ? AND group_id = ?'
    ).bind(now, pollId, groupId).run();
    return jsonResponse({ success: true, pollId, closedAt: now });
  } catch (error) {
    console.error('[Group Chat Polls] close failed:', error);
    return errorResponse('POLL_CLOSE_FAILED', 'The poll could not be closed.', 503);
  }
}
