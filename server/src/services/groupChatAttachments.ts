import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { requireGroupMember } from '../middleware/permissions';
import {
  consumeGroupChatActionRateLimit,
  getGroupChatSendPermission,
  getMessageReceiptStats,
} from './chat';

export const MAX_GROUP_CHAT_ATTACHMENT_BYTES = 1_800_000;
const MAX_GROUP_CHAT_ATTACHMENT_REQUEST_BYTES = MAX_GROUP_CHAT_ATTACHMENT_BYTES + 64_000;
const GROUP_CHAT_ATTACHMENT_MIME_TYPES = new Set([
  'image/jpeg', 'image/png', 'image/webp', 'image/gif', 'application/pdf', 'audio/mp4',
]);


export const MAX_GROUP_CHAT_VOICE_DURATION_MS = 120_000;
const MIN_GROUP_CHAT_VOICE_DURATION_MS = 1_000;

function readUint32(bytes: Uint8Array, offset: number): number | null {
  if (offset < 0 || offset + 4 > bytes.length) return null;
  return bytes[offset] * 0x1000000 + (bytes[offset + 1] << 16) + (bytes[offset + 2] << 8) + bytes[offset + 3];
}

function readUint64(bytes: Uint8Array, offset: number): number | null {
  const high = readUint32(bytes, offset);
  const low = readUint32(bytes, offset + 4);
  if (high == null || low == null) return null;
  const value = high * 0x1_0000_0000 + low;
  return Number.isSafeInteger(value) ? value : null;
}

interface Mp4Box { start: number; end: number; type: string; headerSize: number }
function findMp4Boxes(bytes: Uint8Array, start: number, end: number): Mp4Box[] {
  const boxes: Mp4Box[] = [];
  let offset = start;
  while (offset + 8 <= end) {
    let size = readUint32(bytes, offset);
    const type = String.fromCharCode(bytes[offset + 4], bytes[offset + 5], bytes[offset + 6], bytes[offset + 7]);
    let headerSize = 8;
    if (size === 1) {
      const extendedSize = readUint64(bytes, offset + 8);
      if (extendedSize == null || extendedSize > end - offset) return [];
      size = extendedSize;
      headerSize = 16;
    } else if (size === 0) {
      size = end - offset;
    }
    if (size == null || size < headerSize || offset + size > end) return [];
    boxes.push({ start: offset, end: offset + size, type, headerSize });
    offset += size;
  }
  return offset === end ? boxes : [];
}

export interface GroupChatMp4AudioInfo { durationMs: number; hasAudioTrack: boolean; hasVideoTrack: boolean }
export function inspectGroupChatM4a(bytes: Uint8Array): GroupChatMp4AudioInfo | null {
  if (bytes.length < 32 || String.fromCharCode(bytes[4], bytes[5], bytes[6], bytes[7]) !== 'ftyp') return null;
  const brand = String.fromCharCode(bytes[8], bytes[9], bytes[10], bytes[11]);
  if (!['M4A ', 'M4B ', 'isom', 'iso2', 'mp41', 'mp42'].includes(brand)) return null;
  const moov = findMp4Boxes(bytes, 0, bytes.length).find(box => box.type === 'moov');
  if (!moov) return null;
  const children = findMp4Boxes(bytes, moov.start + moov.headerSize, moov.end);
  const mvhd = children.find(box => box.type === 'mvhd');
  if (!mvhd) return null;
  const version = bytes[mvhd.start + mvhd.headerSize];
  const timescaleOffset = version === 0 ? mvhd.start + mvhd.headerSize + 12 : version === 1 ? mvhd.start + mvhd.headerSize + 20 : -1;
  const durationOffset = version === 0 ? mvhd.start + mvhd.headerSize + 16 : version === 1 ? mvhd.start + mvhd.headerSize + 24 : -1;
  const timescale = timescaleOffset >= 0 ? readUint32(bytes, timescaleOffset) : null;
  const duration = durationOffset < 0 ? null : version === 0 ? readUint32(bytes, durationOffset) : readUint64(bytes, durationOffset);
  if (!timescale || duration == null || duration <= 0) return null;
  let hasAudioTrack = false;
  let hasVideoTrack = false;
  for (const trak of children.filter(box => box.type === 'trak')) {
    const trakChildren = findMp4Boxes(bytes, trak.start + trak.headerSize, trak.end);
    const mdia = trakChildren.find(box => box.type === 'mdia');
    if (!mdia) continue;
    const mdiaChildren = findMp4Boxes(bytes, mdia.start + mdia.headerSize, mdia.end);
    const hdlr = mdiaChildren.find(box => box.type === 'hdlr');
    if (!hdlr) continue;
    const handlerOffset = hdlr.start + hdlr.headerSize + 8;
    const handler = String.fromCharCode(bytes[handlerOffset], bytes[handlerOffset + 1], bytes[handlerOffset + 2], bytes[handlerOffset + 3]);
    if (handler === 'soun') hasAudioTrack = true;
    if (handler === 'vide') hasVideoTrack = true;
  }
  const durationMs = Math.round(duration * 1000 / timescale);
  if (!Number.isSafeInteger(durationMs) || durationMs < MIN_GROUP_CHAT_VOICE_DURATION_MS || durationMs > MAX_GROUP_CHAT_VOICE_DURATION_MS) return null;
  return { durationMs, hasAudioTrack, hasVideoTrack };
}

export function detectGroupChatAttachmentMime(bytes: Uint8Array): string | null {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'image/jpeg';
  if (bytes.length >= 8 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47 &&
      bytes[4] === 0x0d && bytes[5] === 0x0a && bytes[6] === 0x1a && bytes[7] === 0x0a) return 'image/png';
  if (bytes.length >= 12 && bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46 &&
      bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50) return 'image/webp';
  if (bytes.length >= 6 && bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46 &&
      bytes[3] === 0x38 && (bytes[4] === 0x37 || bytes[4] === 0x39) && bytes[5] === 0x61) return 'image/gif';
  if (inspectGroupChatM4a(bytes)) return 'audio/mp4';
  if (bytes.length >= 5 && bytes[0] === 0x25 && bytes[1] === 0x50 && bytes[2] === 0x44 &&
      bytes[3] === 0x46 && bytes[4] === 0x2d) return 'application/pdf';
  return null;
}

export function sanitizeGroupChatAttachmentName(value: string): string {
  const clean = value.replace(/[\/\\\u0000-\u001f\u007f]/g, '_')
    .replace(/[<>:"|?*]/g, '_').trim().slice(0, 120);
  return clean || 'attachment';
}

type BoundedBodyResult =
  | { ok: true; bytes: Uint8Array }
  | { ok: false; tooLarge: boolean };

async function readBoundedBinaryBody(
  body: ReadableStream<Uint8Array> | null,
  maxBytes: number,
): Promise<BoundedBodyResult> {
  if (!body) return { ok: false, tooLarge: false };
  const reader = body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        try { await reader.cancel(); } catch {}
        return { ok: false, tooLarge: true };
      }
      chunks.push(value);
    }
    const bytes = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return { ok: true, bytes };
  } catch {
    try { await reader.cancel(); } catch {}
    return { ok: false, tooLarge: false };
  } finally {
    try { reader.releaseLock(); } catch {}
  }
}

interface ExistingGroupAttachment {
  id: string;
  timestamp: number;
  attachment_id: string | null;
  file_name: string | null;
  mime_type: string | null;
  file_size: number | null;
  checksum: string | null;
  duration_ms: number | null;
}

async function findExistingAttachment(
  groupId: string,
  senderId: string,
  clientNonce: string,
  env: Env,
): Promise<ExistingGroupAttachment | null> {
  return env.DB.prepare(
    `SELECT m.id, m.timestamp, a.id AS attachment_id, a.file_name, a.mime_type,
            a.file_size, a.checksum, a.duration_ms
     FROM chat_messages m
     LEFT JOIN group_chat_attachments a ON a.message_id = m.id
     WHERE m.group_id = ? AND m.sender_id = ? AND m.client_nonce = ? LIMIT 1`
  ).bind(groupId, senderId, clientNonce).first<ExistingGroupAttachment>();
}

function attachmentMessage(
  groupId: string,
  user: UserContext,
  senderGradeSection: string,
  existing: ExistingGroupAttachment,
) {
  return {
    id: existing.id,
    groupId,
    senderId: user.userId,
    senderName: user.fullName,
    senderGradeSection,
    text: '',
    timestamp: existing.timestamp,
    replyToMessageId: null,
    messageType: 'USER',
    attachmentId: existing.attachment_id,
    attachmentFileName: existing.file_name,
    attachmentMimeType: existing.mime_type,
    attachmentFileSize: existing.file_size,
    attachmentDurationMs: existing.duration_ms,
  };
}

export async function handleUploadGroupChatAttachment(
  groupId: string,
  user: UserContext,
  request: Request,
  env: Env,
): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  const permission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);
  if (!permission.allowed) {
    return errorResponse('READ_ONLY_GROUP', 'لا تملك صلاحية إرسال مرفقات في هذه المجموعة.', 403);
  }

  const declaredLength = request.headers.get('content-length');
  if (declaredLength !== null) {
    const parsedLength = Number(declaredLength);
    if (!Number.isFinite(parsedLength) || parsedLength < 0 || parsedLength > MAX_GROUP_CHAT_ATTACHMENT_REQUEST_BYTES) {
      return errorResponse('GROUP_ATTACHMENT_TOO_LARGE', 'حجم المرفق أكبر من الحد المسموح (1.8 ميجابايت).', 413);
    }
  }
  const contentType = request.headers.get('content-type') || '';
  if (!contentType.toLowerCase().includes('multipart/form-data')) {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'يجب إرسال المرفق بصيغة multipart/form-data.', 415);
  }
  const boundedBody = await readBoundedBinaryBody(request.body, MAX_GROUP_CHAT_ATTACHMENT_REQUEST_BYTES);
  if (!boundedBody.ok) {
    return boundedBody.tooLarge
      ? errorResponse('GROUP_ATTACHMENT_TOO_LARGE', 'حجم طلب المرفق أكبر من الحد المسموح.', 413)
      : errorResponse('INVALID_GROUP_ATTACHMENT', 'تعذر قراءة ملف المرفق.', 400);
  }

  let form: FormData;
  try {
    const headers = new Headers();
    headers.set('Content-Type', contentType);
    form = await new Request(request.url, { method: 'POST', headers, body: boundedBody.bytes }).formData();
  } catch {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'صيغة طلب المرفق غير صالحة.', 400);
  }
  const filePart = form.get('file');
  if (!filePart || typeof filePart === 'string' || !('arrayBuffer' in filePart)) {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'لم يتم إرفاق ملف صالح.', 422);
  }
  const file = filePart as File;
  if (file.size < 1 || file.size > MAX_GROUP_CHAT_ATTACHMENT_BYTES) {
    return errorResponse('GROUP_ATTACHMENT_TOO_LARGE', 'يجب أن يكون حجم المرفق بين 1 بايت و1.8 ميجابايت.', 413);
  }
  const clientNonce = String(form.get('clientNonce') || '').trim();
  if (clientNonce.length < 8 || clientNonce.length > 128) {
    return errorResponse('INVALID_GROUP_ATTACHMENT_NONCE', 'معرّف إرسال المرفق غير صالح.', 422);
  }

  let fileBytes: Uint8Array;
  try {
    fileBytes = new Uint8Array(await file.arrayBuffer());
  } catch {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'تعذر قراءة محتوى الملف كاملاً.', 400);
  }
  if (fileBytes.byteLength !== file.size) {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'تعذر قراءة محتوى الملف كاملاً.', 400);
  }
  const detectedMime = detectGroupChatAttachmentMime(fileBytes);
  const declaredMime = file.type.toLowerCase().split(';')[0].trim();
  if (!detectedMime || !GROUP_CHAT_ATTACHMENT_MIME_TYPES.has(detectedMime) ||
      (declaredMime && declaredMime !== 'application/octet-stream' && declaredMime !== detectedMime)) {
    return errorResponse('UNSUPPORTED_GROUP_ATTACHMENT_TYPE', 'نوع الملف غير مدعوم أو لا يطابق محتواه.', 415);
  }
  const durationPart = form.get('durationMs');
  let durationMs: number | null = null;
  if (detectedMime === 'audio/mp4') {
    const rawDuration = typeof durationPart === 'string' ? durationPart.trim() : '';
    if (!/^\d{1,6}$/.test(rawDuration)) {
      return errorResponse('INVALID_VOICE_DURATION', 'Voice notes must include a valid duration.', 422);
    }
    const declaredDuration = Number(rawDuration);
    const audioInfo = inspectGroupChatM4a(fileBytes);
    if (!audioInfo || !audioInfo.hasAudioTrack || audioInfo.hasVideoTrack ||
        declaredDuration < MIN_GROUP_CHAT_VOICE_DURATION_MS || declaredDuration > MAX_GROUP_CHAT_VOICE_DURATION_MS ||
        Math.abs(declaredDuration - audioInfo.durationMs) > 2_000) {
      return errorResponse('INVALID_VOICE_NOTE', 'The M4A file is invalid or its audio duration is outside the 1-120 second limit.', 422);
    }
    durationMs = audioInfo.durationMs;
  } else if (durationPart != null) {
    return errorResponse('INVALID_GROUP_ATTACHMENT', 'Duration metadata is supported only for voice notes.', 400);
  }
  const fileName = sanitizeGroupChatAttachmentName(file.name || (detectedMime === 'audio/mp4' ? 'voice-note.m4a' : 'attachment'));
  const checksumBuffer = await crypto.subtle.digest('SHA-256', fileBytes);
  const checksum = Array.from(new Uint8Array(checksumBuffer), byte => byte.toString(16).padStart(2, '0')).join('');
  const senderGradeSection = String(user.gradeId || '') + ' — ' + String(user.sectionId || '');

  try {
    const existing = await findExistingAttachment(groupId, user.userId, clientNonce, env);
    if (existing) {
      if (existing.checksum !== checksum || !existing.attachment_id || existing.duration_ms !== durationMs) {
        return errorResponse('GROUP_ATTACHMENT_IDEMPOTENCY_CONFLICT', 'أعيد استخدام معرّف الإرسال مع ملف مختلف.', 409);
      }
      return jsonResponse({
        success: true,
        duplicate: true,
        message: attachmentMessage(groupId, user, senderGradeSection, existing),
      });
    }
  } catch {
    return errorResponse('GROUP_ATTACHMENT_UPLOAD_UNAVAILABLE', 'تعذر التحقق من حالة إرسال المرفق.', 503);
  }

  const rateLimit = await consumeGroupChatActionRateLimit(groupId, user.userId, env);
  if (rateLimit === 'LIMITED') {
    return errorResponse('RATE_LIMIT_EXCEEDED', 'أرسلت مرفقات كثيرة خلال وقت قصير. انتظر قليلاً ثم حاول مجدداً.', 429);
  }
  if (rateLimit !== 'ALLOWED') {
    return errorResponse('CHAT_RATE_LIMIT_UNAVAILABLE', 'تعذر التحقق من حد إرسال المرفقات.', 503);
  }

  const messageId = generateId('msg');
  const attachmentId = generateId('gca');
  const mediaId = generateId('med');
  const now = Date.now();
  try {
    await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO chat_messages
           (id, group_id, sender_id, sender_name, sender_grade_section, text,
            timestamp, message_type, client_nonce)
         VALUES (?, ?, ?, ?, ?, '', ?, 'USER', ?)`
      ).bind(messageId, groupId, user.userId, user.fullName, senderGradeSection, now, clientNonce),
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
               AND m.client_nonce = ? AND m.recipients_snapshotted_at IS NULL
           )`
      ).bind(messageId, now, groupId, user.userId, messageId, groupId, user.userId, clientNonce),
      env.DB.prepare(
        `UPDATE chat_messages SET recipients_snapshotted_at = ?
         WHERE id = ? AND group_id = ? AND sender_id = ?
           AND client_nonce = ? AND recipients_snapshotted_at IS NULL`
      ).bind(now, messageId, groupId, user.userId, clientNonce),
      env.DB.prepare(
        `INSERT INTO media_blobs
           (id, mime_type, data, file_size, checksum, uploaded_by, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`
      ).bind(mediaId, detectedMime, fileBytes, fileBytes.byteLength, checksum, user.userId, now),
      env.DB.prepare(
        `INSERT INTO group_chat_attachments
           (id, group_id, message_id, media_id, uploader_id, file_name,
            mime_type, file_size, checksum, created_at, duration_ms)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(attachmentId, groupId, messageId, mediaId, user.userId, fileName, detectedMime, fileBytes.byteLength, checksum, now, durationMs),
    ]);
  } catch {
    // A retry may race the first upload. Resolve only an exact nonce+checksum match.
    try {
      const existing = await findExistingAttachment(groupId, user.userId, clientNonce, env);
      if (existing) {
        if (existing.checksum !== checksum || !existing.attachment_id || existing.duration_ms !== durationMs) {
          return errorResponse('GROUP_ATTACHMENT_IDEMPOTENCY_CONFLICT', 'أعيد استخدام معرّف الإرسال مع ملف مختلف.', 409);
        }
        return jsonResponse({
          success: true,
          duplicate: true,
          message: attachmentMessage(groupId, user, senderGradeSection, existing),
        });
      }
    } catch {
      // Fall through to the safe generic persistence error.
    }
    return errorResponse('GROUP_ATTACHMENT_UPLOAD_FAILED', 'تعذر حفظ المرفق ورسالة المجموعة بصورة ذرّية.', 503);
  }

  const stats = await getMessageReceiptStats(env, messageId);
  const message = {
    id: messageId,
    groupId,
    senderId: user.userId,
    senderName: user.fullName,
    senderGradeSection,
    text: '',
    timestamp: now,
    replyToMessageId: null,
    messageType: 'USER',
    status: stats.status,
    recipientCount: stats.recipientCount,
    deliveredCount: stats.deliveredCount,
    readCount: stats.readCount,
    readReceiptEligibleCount: stats.readReceiptEligibleCount,
    editedAt: null,
    deletedAt: null,
    reactions: [],
    attachmentId,
    attachmentFileName: fileName,
    attachmentMimeType: detectedMime,
    attachmentFileSize: fileBytes.byteLength,
    attachmentDurationMs: durationMs,
  };

  try {
    const chatStub = env.CHAT.get(env.CHAT.idFromName(groupId));
    await chatStub.fetch(new Request('http://internal/broadcast', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'chat_message', ...message }),
    }));
  } catch {
    // D1 is authoritative; history reconciliation exposes the committed attachment.
  }
  return jsonResponse({ success: true, duplicate: false, message }, 201);
}

export async function handleGetGroupChatAttachment(
  groupId: string,
  attachmentId: string,
  user: UserContext,
  env: Env,
): Promise<Response> {
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;
  if (!attachmentId.trim() || attachmentId.length > 128) {
    return errorResponse('INVALID_GROUP_ATTACHMENT_ID', 'معرّف المرفق غير صالح.', 422);
  }
  try {
    const row = await env.DB.prepare(
      `SELECT a.file_name, a.mime_type, a.file_size, b.data
       FROM group_chat_attachments a
       INNER JOIN chat_messages m ON m.id = a.message_id AND m.group_id = a.group_id
       INNER JOIN media_blobs b ON b.id = a.media_id
       WHERE a.id = ? AND a.group_id = ? AND m.deleted_at IS NULL LIMIT 1`
    ).bind(attachmentId, groupId).first<{
      file_name: string;
      mime_type: string;
      file_size: number;
      data: ArrayBuffer | Uint8Array | number[];
    }>();
    if (!row?.data) {
      return errorResponse('GROUP_ATTACHMENT_NOT_FOUND', 'المرفق غير موجود أو لا تملك صلاحية الوصول إليه.', 404);
    }
    const data = row.data instanceof ArrayBuffer || row.data instanceof Uint8Array
      ? row.data : new Uint8Array(row.data);
    if (data.byteLength !== row.file_size || data.byteLength < 1 || data.byteLength > MAX_GROUP_CHAT_ATTACHMENT_BYTES) {
      return errorResponse('GROUP_ATTACHMENT_CORRUPT', 'تعذر التحقق من سلامة المرفق المحفوظ.', 503);
    }
    const safeName = sanitizeGroupChatAttachmentName(row.file_name);
    const asciiFallbackName = safeName.replace(/[^\x20-\x7E]/g, '_').replace(/["\\]/g, '_');
    return new Response(data, {
      status: 200,
      headers: {
        'Content-Type': row.mime_type,
        'Content-Length': String(row.file_size),
        'Content-Disposition': 'attachment; filename="' + asciiFallbackName +
          "; filename*=UTF-8''" + encodeURIComponent(safeName),
        'Cache-Control': 'private, no-store',
        'X-Content-Type-Options': 'nosniff',
      },
    });
  } catch {
    return errorResponse('GROUP_ATTACHMENT_DOWNLOAD_FAILED', 'تعذر تحميل مرفق المجموعة.', 503);
  }
}
