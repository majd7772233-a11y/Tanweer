import { Env, UserContext } from '../env';
import { decryptSensitivePayload, encryptSensitivePayload, generateRecoveryCode, hashString } from '../lib/crypto';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { isPushProvisioned, sendPushToUsers } from './push';

export const RECOVERY_NOTIFICATION_TYPE = 'RECOVERY_CODE_RESET';
const RECOVERY_CODE_MAX_USES = 2147483647;
const NEVER_EXPIRES = Number.MAX_SAFE_INTEGER;

type NotificationStateRow = {
  id: string;
  type: string;
  read_at: number | null;
  archived_at: number | null;
};

export function buildRecoveryCodeRotationStatements(
  db: D1Database, userId: string, tokenId: string, tokenHash: string,
  encryptedPayload: string, actorId: string, now: number
): D1PreparedStatement[] {
  const notificationId = generateId('ntf');
  return [
    db.prepare(`UPDATE users SET recovery_code_hash = ?, updated_at = ?
      WHERE id = ? AND COALESCE(status, 'ACTIVE') != 'DISABLED'`).bind(tokenHash, now, userId),
    db.prepare(`UPDATE user_recovery_tokens SET revoked = 1
      WHERE user_id = ? AND type IN ('RECOVERY_CODE', 'TEMP_PASSWORD') AND revoked = 0`).bind(userId),
    db.prepare(`DELETE FROM user_notifications WHERE user_id = ? AND type = ?`).bind(userId, RECOVERY_NOTIFICATION_TYPE),
    db.prepare(`INSERT INTO user_recovery_tokens
      (id, user_id, token_hash, type, max_uses, uses_count, expires_at, revoked, created_by, created_at)
      VALUES (?, ?, ?, 'RECOVERY_CODE', ?, 0, ?, 0, ?, ?)`)
      .bind(tokenId, userId, tokenHash, RECOVERY_CODE_MAX_USES, NEVER_EXPIRES, actorId, now),
    db.prepare(`INSERT INTO user_notifications
      (id, user_id, type, title, body, encrypted_payload, related_id, created_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?)`).bind(
        notificationId, userId, RECOVERY_NOTIFICATION_TYPE,
        'تم إصدار رمز استرداد جديد',
        'رمز الاسترداد الدائم لحسابك جاهز. لا تنتهي صلاحيته بمرور الوقت، ويبقى صالحاً حتى تغييره أو إلغائه من الإدارة. لا تشاركه مع أي شخص.',
        encryptedPayload, tokenId, now
      ),
  ];
}

export async function handleGenerateMyRecoveryCode(user: UserContext, env: Env): Promise<Response> {
  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) return errorResponse('CONFIG_ERROR', 'مفتاح حماية رمز الاسترداد غير مهيأ في الخادم', 500);
  if (typeof env.DB.batch !== 'function') return errorResponse('RECOVERY_ROTATION_UNAVAILABLE', 'قاعدة البيانات لا تدعم تحديث رمز الاسترداد بصورة ذرية حالياً', 503);

  const recoveryCode = generateRecoveryCode();
  const tokenHash = await hashString(recoveryCode.replace(/[\s-]/g, '').toUpperCase(), pepper);
  const encryptedPayload = await encryptSensitivePayload(JSON.stringify({ recoveryCode }), pepper);
  const tokenId = generateId('rec_tok');
  try {
    const results = await env.DB.batch(buildRecoveryCodeRotationStatements(
      env.DB, user.userId, tokenId, tokenHash, encryptedPayload, user.userId, Date.now()
    ));
    if (results.length !== 5 || results.some((result, index) => [0, 3, 4].includes(index) && result.meta?.changes !== 1)) {
      return errorResponse('RECOVERY_ROTATION_FAILED', 'تعذر حفظ رمز الاسترداد الجديد ورسالة التسليم بصورة مكتملة', 500);
    }
  } catch (error) {
    console.error('Failed to rotate the authenticated user recovery code:', error);
    return errorResponse('RECOVERY_ROTATION_FAILED', 'تعذر تحديث رمز الاسترداد حالياً. لم يتم تأكيد العملية.', 503);
  }
  return jsonResponse({ success: true, recoveryCode, message: 'تم تغيير رمز الاسترداد. الرمز الجديد دائم حتى تغييره أو إلغائه.' });
}

const RELATED_ID_TYPES = new Set([
  'PRIVATE_MESSAGE',
  'GROUP_CHAT_MENTION',
  'HOMEWORK_PUBLISHED',
  'HOMEWORK_REMINDER',
  'HOMEWORK_UPDATED',
  'HOMEWORK_RETURNED',
  'HOMEWORK_GRADED',
  'HOMEWORK_TEACHER_NOTE',
  'HOMEWORK_CLOSED',
]);

const GROUP_ID_TYPES = new Set([
  'GROUP_CHAT_MENTION',
  'HOMEWORK_PUBLISHED',
  'HOMEWORK_REMINDER',
  'HOMEWORK_UPDATED',
  'HOMEWORK_RETURNED',
  'HOMEWORK_GRADED',
  'HOMEWORK_TEACHER_NOTE',
  'HOMEWORK_CLOSED',
]);

export type HomeworkNotificationType =
  | 'HOMEWORK_PUBLISHED'
  | 'HOMEWORK_REMINDER'
  | 'HOMEWORK_UPDATED'
  | 'HOMEWORK_RETURNED'
  | 'HOMEWORK_GRADED'
  | 'HOMEWORK_TEACHER_NOTE'
  | 'HOMEWORK_CLOSED';

export async function dispatchHomeworkNotifications(
  dbOrEnv: D1Database | Env,
  params: {
    userIds: string[];
    type: HomeworkNotificationType;
    title: string;
    body: string;
    titleEn?: string;
    bodyEn?: string;
    homeworkId: string;
    groupId: string;
    dedupeKey: string;
    createdAt?: number;
  }
): Promise<void> {
  const db: D1Database = 'DB' in dbOrEnv ? dbOrEnv.DB : dbOrEnv;
  const env: Env | null = 'DB' in dbOrEnv ? dbOrEnv : null;

  const uniqueUsers = Array.from(new Set(params.userIds.filter(Boolean)));
  if (uniqueUsers.length === 0) return;

  const now = params.createdAt ?? Date.now();
  let alreadyNotified = new Set<string>();
  try {
    const existingRows = await db.prepare(
      `SELECT user_id FROM user_notifications WHERE type = ? AND related_id = ? AND dedupe_key = ?`
    ).bind(params.type, params.homeworkId, params.dedupeKey).all<{ user_id: string }>();
    alreadyNotified = new Set((existingRows.results || []).map(r => r.user_id));
  } catch {
    alreadyNotified = new Set<string>();
  }

  const targetUsers = uniqueUsers.filter(uid => !alreadyNotified.has(uid));
  if (targetUsers.length === 0) return;

  const notificationIdsByUser = new Map<string, string>();
  const stmts = targetUsers.map(userId => {
    const ntfId = generateId('ntf');
    notificationIdsByUser.set(userId, ntfId);
    return db.prepare(
      `INSERT OR IGNORE INTO user_notifications (
         id, user_id, type, title, body, encrypted_payload, related_id, created_at, group_id, dedupe_key, title_en, body_en
       ) VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?)`
    ).bind(
      ntfId,
      userId,
      params.type,
      params.title,
      params.body,
      params.homeworkId,
      now,
      params.groupId,
      params.dedupeKey,
      params.titleEn?.trim() || null,
      params.bodyEn?.trim() || null
    );
  });

  try {
    if (typeof db.batch === 'function') {
      await db.batch(stmts);
    } else {
      for (const s of stmts) await s.run();
    }
  } catch (err) {
    console.error('Non-fatal homework notification dispatch failure:', err);
  }

  if (env && isPushProvisioned(env)) {
    try {
      await sendPushToUsers(env, {
        notificationIdsByUser,
        userIds: targetUsers,
        title: params.title,
        body: params.body,
        titleEn: params.titleEn,
        bodyEn: params.bodyEn,
        eventType: params.type,
        homeworkId: params.homeworkId,
        groupId: params.groupId,
        now,
      });
    } catch (pushErr) {
      console.error('Non-fatal FCM HTTP v1 push dispatch failure:', pushErr);
    }
  }
}

/** Returns only the signed-in account's private notifications, separated by active/archive state. */
export async function handleGetMyNotifications(
  user: UserContext,
  env: Env,
  archived = false
): Promise<Response> {
  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) return errorResponse('CONFIG_ERROR', 'مفتاح قراءة الإشعارات الخاصة غير مهيأ في الخادم', 500);

  const activeQuery = `SELECT n.id, n.type, n.title, n.body, n.encrypted_payload, n.related_id,
          n.created_at, n.read_at, n.archived_at, n.group_id
       FROM user_notifications n
       WHERE n.user_id = ?
         AND n.archived_at IS NULL
         AND (n.type != ? OR EXISTS (
           SELECT 1 FROM user_recovery_tokens r
           JOIN users u ON u.id = r.user_id
           WHERE r.id = n.related_id AND r.user_id = n.user_id
             AND r.type = 'RECOVERY_CODE' AND r.revoked = 0
             AND r.token_hash = u.recovery_code_hash
         ))
       ORDER BY n.created_at DESC LIMIT 100`;
  const archivedQuery = `SELECT n.id, n.type, n.title, n.body, n.encrypted_payload, n.related_id,
          n.created_at, n.read_at, n.archived_at, n.group_id
       FROM user_notifications n
       WHERE n.user_id = ?
         AND n.archived_at IS NOT NULL
         AND n.type != ?
       ORDER BY n.created_at DESC LIMIT 100`;

  try {
    const rows = archived
      ? await env.DB.prepare(archivedQuery).bind(user.userId, RECOVERY_NOTIFICATION_TYPE).all<{
          id: string; type: string; title: string; body: string;
          encrypted_payload: string | null; related_id: string | null; created_at: number;
          read_at: number | null; archived_at: number | null; group_id: string | null;
        }>()
      : await env.DB.prepare(activeQuery).bind(user.userId, RECOVERY_NOTIFICATION_TYPE).all<{
          id: string; type: string; title: string; body: string;
          encrypted_payload: string | null; related_id: string | null; created_at: number;
          read_at: number | null; archived_at: number | null; group_id: string | null;
        }>();

    const notifications = await Promise.all((rows.results || []).map(async row => {
      let recoveryCode: string | null = null;
      if (!archived && row.type === RECOVERY_NOTIFICATION_TYPE && row.encrypted_payload) {
        const payload = JSON.parse(await decryptSensitivePayload(row.encrypted_payload, pepper)) as { recoveryCode?: string };
        recoveryCode = typeof payload.recoveryCode === 'string' ? payload.recoveryCode : null;
      }
      return {
        id: row.id,
        type: row.type,
        title: row.title,
        body: row.body,
        createdAt: row.created_at,
        readAt: row.read_at ?? null,
        archivedAt: row.archived_at ?? null,
        relatedId: RELATED_ID_TYPES.has(row.type) ? row.related_id : null,
        groupId: GROUP_ID_TYPES.has(row.type) ? row.group_id : null,
        recoveryCode,
      };
    }));
    return jsonResponse({ success: true, notifications });
  } catch (error) {
    console.error('Failed to load private account notifications:', error);
    return errorResponse('NOTIFICATIONS_UNAVAILABLE', 'تعذر فتح الإشعارات الخاصة حالياً. أعد المحاولة لاحقاً.', 503);
  }
}

async function getOwnedNotification(
  user: UserContext,
  env: Env,
  notificationId: string
): Promise<NotificationStateRow | null> {
  return env.DB.prepare(
    `SELECT id, type, read_at, archived_at
     FROM user_notifications
     WHERE id = ? AND user_id = ?
     LIMIT 1`
  ).bind(notificationId, user.userId).first<NotificationStateRow>();
}

function recoveryNotificationMutationError(): Response {
  return errorResponse(
    'RECOVERY_NOTIFICATION_MANAGED_IN_PROFILE',
    'رسالة رمز الاسترداد تُدار من قسم رمز الاسترداد في الملف الشخصي ولا يمكن أرشفتها أو تعديل قراءتها من مركز الإشعارات.',
    409
  );
}

export async function handleMarkMyNotificationRead(
  user: UserContext,
  notificationId: string,
  env: Env
): Promise<Response> {
  if (!notificationId.trim()) return errorResponse('INVALID_NOTIFICATION_ID', 'معرّف الإشعار غير صالح.', 400);
  try {
    const current = await getOwnedNotification(user, env, notificationId);
    if (!current) return errorResponse('NOTIFICATION_NOT_FOUND', 'الإشعار غير موجود في حسابك.', 404);
    if (current.type === RECOVERY_NOTIFICATION_TYPE) return recoveryNotificationMutationError();
    if (current.archived_at != null) return errorResponse('NOTIFICATION_ARCHIVED', 'أُرشف هذا الإشعار بالفعل.', 409);

    if (current.read_at == null) {
      await env.DB.prepare(
        `UPDATE user_notifications
         SET read_at = ?
         WHERE id = ? AND user_id = ? AND read_at IS NULL AND archived_at IS NULL AND type != ?`
      ).bind(Date.now(), notificationId, user.userId, RECOVERY_NOTIFICATION_TYPE).run();
    }

    const updated = await getOwnedNotification(user, env, notificationId);
    if (!updated || updated.read_at == null) {
      return errorResponse('NOTIFICATION_UPDATE_FAILED', 'لم يؤكد الخادم تحديث حالة قراءة الإشعار.', 503);
    }
    return jsonResponse({
      success: true,
      notificationId,
      readAt: updated.read_at,
      archivedAt: updated.archived_at ?? null,
    });
  } catch (error) {
    console.error('Failed to mark account notification as read:', error);
    return errorResponse('NOTIFICATION_UPDATE_FAILED', 'تعذر تحديث الإشعار حالياً.', 503);
  }
}

export async function handleArchiveMyNotification(
  user: UserContext,
  notificationId: string,
  env: Env
): Promise<Response> {
  if (!notificationId.trim()) return errorResponse('INVALID_NOTIFICATION_ID', 'معرّف الإشعار غير صالح.', 400);
  try {
    const current = await getOwnedNotification(user, env, notificationId);
    if (!current) return errorResponse('NOTIFICATION_NOT_FOUND', 'الإشعار غير موجود في حسابك.', 404);
    if (current.type === RECOVERY_NOTIFICATION_TYPE) return recoveryNotificationMutationError();

    if (current.archived_at == null) {
      const now = Date.now();
      await env.DB.prepare(
        `UPDATE user_notifications
         SET archived_at = ?, read_at = COALESCE(read_at, ?)
         WHERE id = ? AND user_id = ? AND archived_at IS NULL AND type != ?`
      ).bind(now, now, notificationId, user.userId, RECOVERY_NOTIFICATION_TYPE).run();
    }

    const updated = await getOwnedNotification(user, env, notificationId);
    if (!updated || updated.archived_at == null) {
      return errorResponse('NOTIFICATION_UPDATE_FAILED', 'لم يؤكد الخادم أرشفة الإشعار.', 503);
    }
    return jsonResponse({
      success: true,
      notificationId,
      readAt: updated.read_at,
      archivedAt: updated.archived_at,
    });
  } catch (error) {
    console.error('Failed to archive account notification:', error);
    return errorResponse('NOTIFICATION_UPDATE_FAILED', 'تعذرت أرشفة الإشعار حالياً.', 503);
  }
}

export async function handleRestoreMyNotification(
  user: UserContext,
  notificationId: string,
  env: Env
): Promise<Response> {
  if (!notificationId.trim()) return errorResponse('INVALID_NOTIFICATION_ID', 'معرّف الإشعار غير صالح.', 400);
  try {
    const current = await getOwnedNotification(user, env, notificationId);
    if (!current) return errorResponse('NOTIFICATION_NOT_FOUND', 'الإشعار غير موجود في حسابك.', 404);
    if (current.type === RECOVERY_NOTIFICATION_TYPE) return recoveryNotificationMutationError();

    if (current.archived_at != null) {
      await env.DB.prepare(
        `UPDATE user_notifications
         SET archived_at = NULL
         WHERE id = ? AND user_id = ? AND archived_at IS NOT NULL AND type != ?`
      ).bind(notificationId, user.userId, RECOVERY_NOTIFICATION_TYPE).run();
    }

    const updated = await getOwnedNotification(user, env, notificationId);
    if (!updated || updated.archived_at != null) {
      return errorResponse('NOTIFICATION_UPDATE_FAILED', 'لم يؤكد الخادم استعادة الإشعار إلى الوارد.', 503);
    }
    return jsonResponse({
      success: true,
      notificationId,
      readAt: updated.read_at,
      archivedAt: null,
    });
  } catch (error) {
    console.error('Failed to restore account notification:', error);
    return errorResponse('NOTIFICATION_UPDATE_FAILED', 'تعذرت استعادة الإشعار حالياً.', 503);
  }
}
