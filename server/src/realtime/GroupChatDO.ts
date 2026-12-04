import { Env } from '../env';
import { validateGroupChatMentionSelection } from '../services/chat';
import { GroupTypingRegistry, shouldDeliverGroupTypingEvent } from './GroupTypingRegistry';
import { generateId } from '../lib/ids';
import { consumeChatRateLimit, getGroupChatSendPermission, markGroupMessageReceipts, persistGroupChatMessageAndSnapshot, MAX_CHAT_FRAME_BYTES, getChatFrameByteLength, validateChatMessageText } from '../services/chat';

interface ClientSession {
  ws: WebSocket;
  userId: string;
  fullName: string;
  gradeSection: string;
  role: string;
  groupId: string;
  deviceId: string;
  canSend: boolean;
}

export class GroupChatDO {
  state: DurableObjectState;
  env: Env;
  sessions: Map<WebSocket, ClientSession>;
  private rateLimitQueue: Promise<void> = Promise.resolve();
  private readonly typing = new GroupTypingRegistry<WebSocket>();

  constructor(state: DurableObjectState, env: Env) {
    this.state = state;
    this.env = env;
    this.sessions = new Map();
  }

  private broadcastTyping(groupId: string, senderId: string, payload: string): void {
    for (const [socket, target] of this.sessions) {
      if (!shouldDeliverGroupTypingEvent(target, { groupId, userId: senderId })) continue;
      try { socket.send(payload); } catch {
        this.sessions.delete(socket);
        this.typing.remove(socket, Date.now());
      }
    }
  }

  private publishTypingStop(stopped: { groupId: string; userId: string; fullName: string }): void {
    this.broadcastTyping(stopped.groupId, stopped.userId, JSON.stringify({
      type: 'typing_stop',
      groupId: stopped.groupId,
      userId: stopped.userId,
    }));
  }
  private async consumeMessageRateLimit(userId: string): Promise<boolean> {
    const previous = this.rateLimitQueue;
    let release!: () => void;
    this.rateLimitQueue = new Promise<void>((resolve) => { release = resolve; });
    await previous;
    try { return await consumeChatRateLimit(this.state.storage, userId); } finally { release(); }
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    if (request.method === 'POST' && url.pathname === '/rate-limit') {
      let data: { userId?: unknown };
      try { data = await request.json() as { userId?: unknown }; } catch { return new Response(JSON.stringify({ success: false }), { status: 400, headers: { 'Content-Type': 'application/json' } }); }
      if (typeof data.userId !== 'string' || !data.userId.trim()) return new Response(JSON.stringify({ success: false }), { status: 400, headers: { 'Content-Type': 'application/json' } });
      try {
        const allowed = await this.consumeMessageRateLimit(data.userId);
        return new Response(JSON.stringify({ success: true, allowed }), { status: allowed ? 200 : 429, headers: { 'Content-Type': 'application/json' } });
      } catch { return new Response(JSON.stringify({ success: false, code: 'CHAT_RATE_LIMIT_UNAVAILABLE' }), { status: 503, headers: { 'Content-Type': 'application/json' } }); }
    }

    if (request.method === 'POST' && url.pathname === '/broadcast') {
      try {
        const data = await request.text(); this.broadcast(data);
        return new Response(JSON.stringify({ success: true }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      } catch { return new Response('Error', { status: 500 }); }
    }

    // WebSocket Upgrade
    if (request.headers.get('Upgrade') === 'websocket') {
      const userId = request.headers.get('X-User-Id');
      const rawName = request.headers.get('X-User-Name');
      const rawGrade = request.headers.get('X-User-Grade-Section');
      const verifiedRole = request.headers.get('X-User-Role') || 'STUDENT';
      const groupId = request.headers.get('X-Group-Id') || url.pathname.split('/')[3];

      if (!userId || !rawName || !groupId) {
        return new Response('Unauthorized: Missing verified identity headers', { status: 401 });
      }

      const fullName = decodeURIComponent(rawName);
      const gradeSection = rawGrade ? decodeURIComponent(rawGrade) : '';

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);

      server.accept();

      const session: ClientSession = {
        ws: server,
        userId,
        fullName,
        gradeSection,
        role: verifiedRole,
        groupId,
        deviceId: request.headers.get('X-Device-Id') || '',
        canSend: request.headers.get('X-Can-Send') === '1',
      };

      this.sessions.set(server, session);

      server.addEventListener('message', async (event) => {
        try {
          const frameBytes = getChatFrameByteLength(event.data);
          if (frameBytes > MAX_CHAT_FRAME_BYTES) {
            try { server.send(JSON.stringify({ type: 'message_error', code: 'MESSAGE_BODY_TOO_LARGE', error: 'حجم الرسالة أكبر من الحد المسموح.' })); } catch {}
            server.close(1009, 'Message frame too large'); return;
          }
          const raw = typeof event.data === 'string' ? event.data : new TextDecoder().decode(event.data);
          const parsed = JSON.parse(raw);
          if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return;
          const data = parsed as Record<string, any>;
          if (data.type === 'typing_start' || data.type === 'typing_stop') {
            if (data.groupId !== undefined && data.groupId !== session.groupId) return;
            const now = Date.now();
            if (data.type === 'typing_stop') {
              const stopped = this.typing.stop(server, now);
              if (stopped) this.publishTypingStop(stopped);
              return;
            }

            // Typing is transient and intentionally bypasses the persistent message quota.
            // A current permission read still prevents removed/read-only members from broadcasting.
            if (!session.canSend) return;
            const started = this.typing.start(server, {
              groupId: session.groupId,
              userId: session.userId,
              fullName: session.fullName,
            }, now);
            if (!started.accepted) return;

            let permission: { allowed: boolean; chatPolicy: string; memberRole: string };
            try {
              permission = await getGroupChatSendPermission(session.groupId, session.userId, session.role, this.env);
            } catch {
              const stopped = this.typing.stop(server, Date.now());
              if (stopped) this.publishTypingStop(stopped);
              return;
            }
            const checkedAt = Date.now();
            if (!permission.allowed || !this.typing.isCurrent(server, started.generation, checkedAt)) {
              const stopped = this.typing.stop(server, checkedAt);
              if (stopped) this.publishTypingStop(stopped);
              return;
            }
            this.broadcastTyping(session.groupId, session.userId, JSON.stringify({
              type: 'typing_start',
              groupId: session.groupId,
              userId: session.userId,
              fullName: session.fullName,
              expiresAt: started.expiresAt,
            }));
            return;
          }


           if (data.type === 'message_delivered' || data.type === 'message_read') {
             const rawIds = Array.isArray(data.messageIds) ? data.messageIds : [data.messageId];
             const messageIds = rawIds.filter((id): id is string =>
               typeof id === 'string' && id.trim().length > 0 && id.length <= 128
             );
             if (messageIds.length === 0 || messageIds.length > 100) {
               try { server.send(JSON.stringify({ type: 'message_error', code: 'INVALID_RECEIPT_BATCH' })); } catch {}
               return;
             }
             let receiptRateAllowed = false;
             try { receiptRateAllowed = await this.consumeMessageRateLimit(session.userId); } catch {
               try { server.send(JSON.stringify({ type: 'message_error', code: 'CHAT_RATE_LIMIT_UNAVAILABLE' })); } catch {}
               return;
             }
             if (!receiptRateAllowed) {
               try { server.send(JSON.stringify({ type: 'message_error', code: 'RATE_LIMIT_EXCEEDED' })); } catch {}
               return;
             }
             const updates = await markGroupMessageReceipts(this.env, {
               groupId: session.groupId,
               userId: session.userId,
               deviceId: session.deviceId,
               messageIds,
               kind: data.type === 'message_read' ? 'READ' : 'DELIVERED',
             });
             for (const update of updates) {
               this.broadcastToUser(update.senderId, JSON.stringify({ type: 'message_receipt_update', groupId: session.groupId, ...update }));
             }
             try {
               server.send(JSON.stringify({ type: 'receipt_ack', kind: data.type, messageIds: updates.map(update => update.messageId) }));
             } catch {}
             return;
           }
          const isDeleteMessage = data.type === 'delete_message' || data.action === 'delete_message';
          const hasMessageText = Object.prototype.hasOwnProperty.call(data, 'text');
          if (!isDeleteMessage && !hasMessageText) return;

          // Every supported chat action consumes the persistent per-user/per-group quota.
          // Check before D1 authorization reads so delete operations cannot bypass the guard.
          let rateAllowed = false;
          try { rateAllowed = await this.consumeMessageRateLimit(session.userId); } catch {
            try { server.send(JSON.stringify({ type: 'message_error', code: 'CHAT_RATE_LIMIT_UNAVAILABLE', error: 'تعذر التحقق من حد إرسال الرسائل. حاول مجدداً.' })); } catch {}
            return;
          }
          if (!rateAllowed) {
            try { server.send(JSON.stringify({ type: 'message_error', code: 'RATE_LIMIT_EXCEEDED', error: 'أرسلت رسائل كثيرة خلال وقت قصير. انتظر قليلاً ثم حاول مجدداً.' })); } catch {}
            return;
          }

          // Re-check membership and group policy for every supported chat action.
          // This invalidates already-open sockets immediately after demotion/removal.
          const livePermission = await getGroupChatSendPermission(
            session.groupId,
            session.userId,
            session.role,
            this.env
          );
          if (!livePermission.allowed) {
            try {
              server.send(JSON.stringify({
                type: 'error',
                code: 'READ_ONLY_GROUP',
                message: 'لم تعد تملك صلاحية الإرسال في هذه المجموعة. يمكنك متابعة القراءة فقط.',
              }));
            } catch {}
            return;
          }

          // Handle message deletion action by sender or moderator/teacher/admin
          if (isDeleteMessage) {
            const candidateId = data.messageId ?? data.id;
            if (typeof candidateId !== 'string' || !candidateId.trim() || candidateId.length > 128) {
              try { server.send(JSON.stringify({ type: 'message_error', code: 'INVALID_MESSAGE_ID', error: 'معرّف الرسالة المطلوب حذفه غير صالح.' })); } catch {}
              return;
            }
            const messageId = candidateId;
            // Message deletion is REST-only so every client uses the same server-side
            // membership, ownership/moderation, rate-limit, tombstone and cleanup guards.
            try {
              server.send(JSON.stringify({
                type: 'message_error',
                id: messageId,
                code: 'DELETE_REQUIRES_HTTP',
                error: 'Message deletion is only supported through the authenticated HTTP endpoint.',
              }));
            } catch {}
            return;
          }

          const validation = validateChatMessageText(data.text);
          if (!validation.valid) {
            try { server.send(JSON.stringify({ type: 'message_error', id: typeof data.id === 'string' ? data.id : '', code: validation.code, error: validation.message })); } catch {}
            return;
          }
          const text = validation.text;
          const mentionValidation = await validateGroupChatMentionSelection(this.env, session.groupId, session.userId, text, data.mentionUserIds);
          if (!mentionValidation.valid) {
            try { server.send(JSON.stringify({ type: 'message_error', id: typeof data.id === 'string' ? data.id : '', code: mentionValidation.code, error: mentionValidation.message })); } catch {}
            return;
          }
          const replyToMessageId = data.replyToMessageId == null ? null : data.replyToMessageId;
          if (replyToMessageId !== null) {
            if (typeof replyToMessageId !== 'string' || !replyToMessageId.trim() || replyToMessageId.length > 128) {
              try { server.send(JSON.stringify({ type: 'message_error', code: 'INVALID_REPLY_TARGET', error: 'Invalid reply target.' })); } catch {}
              return;
            }
            const parent = await this.env.DB.prepare(
              'SELECT id FROM chat_messages WHERE id = ? AND group_id = ? AND deleted_at IS NULL LIMIT 1'
            ).bind(replyToMessageId, session.groupId).first<{ id: string }>();
            if (!parent) {
              try { server.send(JSON.stringify({ type: 'message_error', code: 'REPLY_TARGET_NOT_FOUND', error: 'Reply target not found in this group.' })); } catch {}
              return;
            }
          }
          const messageId = (data.id && typeof data.id === 'string' && data.id.length > 3) ? data.id : generateId('msg');
          if (messageId.length > 128) {
            try { server.send(JSON.stringify({ type: 'message_error', id: messageId, code: 'INVALID_MESSAGE_ID' })); } catch {}
            return;
          }
          const now = Date.now();

          // Server-authoritative sender identity from verified session
          const messagePayload: Record<string, any> = {
            type: 'chat_message',
            id: messageId,
            groupId: session.groupId,
            senderId: session.userId,
            senderName: session.fullName,
            senderGradeSection: session.gradeSection,
            senderRole: session.role,
            text: text,
            timestamp: now,
            replyToMessageId,
            mentionUserIds: mentionValidation.userIds,
            messageType: 'USER',
            status: 'SENT_TO_SERVER',
          };

                     // Message row and recipient-device snapshot are committed as one D1 batch.
           try {
             const persistence = await persistGroupChatMessageAndSnapshot(this.env, {
               id: messageId,
               groupId: session.groupId,
               senderId: session.userId,
               senderName: session.fullName,
               senderGradeSection: session.gradeSection,
               text,
               timestamp: now,
               replyToMessageId,
               mentionUserIds: mentionValidation.userIds,
             });
             if (persistence.conflict) {
               server.send(JSON.stringify({
                 type: 'message_error',
                 id: messageId,
                 code: 'MESSAGE_ID_CONFLICT',
                 error: 'معرّف الرسالة مستخدم مسبقاً لرسالة أخرى. لم يتم تأكيد الإرسال.',
               }));
               return;
             }

             messagePayload.timestamp = persistence.timestamp;
             messagePayload.status = persistence.receiptStats.status;
             messagePayload.recipientCount = persistence.receiptStats.recipientCount;
             messagePayload.deliveredCount = persistence.receiptStats.deliveredCount;
             messagePayload.readCount = persistence.receiptStats.readCount;
             messagePayload.readReceiptEligibleCount = persistence.receiptStats.readReceiptEligibleCount;

             if (persistence.wasInserted) {
               this.broadcast(JSON.stringify(messagePayload));
             }

             // An exact persisted retry is safe to ACK, but is not rebroadcast.
             try {
               server.send(JSON.stringify({ type: 'ack', id: messageId, status: 'SENT_TO_SERVER' }));
             } catch {}
           } catch (dbErr) {
            console.error('Failed to persist chat message in DO:', dbErr);
            // Notify the sender that message persistence failed
            try {
              server.send(JSON.stringify({
                type: 'message_error',
                id: messageId,
                error: 'تعذر حفظ الرسالة في قاعدة البيانات'
              }));
            } catch {}
          }
        } catch {
          // ignore malformed packets
        }
      });

      server.addEventListener('close', () => {
        const stoppedTyping = this.typing.remove(server, Date.now());
        if (stoppedTyping) this.publishTypingStop(stoppedTyping);
        this.sessions.delete(server);
      });

      server.addEventListener('error', () => {
        const stoppedTyping = this.typing.remove(server, Date.now());
        if (stoppedTyping) this.publishTypingStop(stoppedTyping);
        this.sessions.delete(server);
      });

      return new Response(null, { status: 101, webSocket: client });
    }

    return new Response('Not WebSocket', { status: 400 });
  }

  broadcastToUser(userId: string, message: string) {
    for (const [ws, session] of this.sessions) {
      if (session.userId !== userId) continue;
      try {
        ws.send(message);
      } catch {
        this.sessions.delete(ws);
      }
    }
  }
  broadcast(message: string) {
    for (const [ws] of this.sessions) {
      try {
        ws.send(message);
      } catch {
        this.sessions.delete(ws);
      }
    }
  }
}
