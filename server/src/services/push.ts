import { Env } from '../env';
import { generateId } from '../lib/ids';

interface ServiceAccountConfig {
  client_email: string;
  private_key: string;
  token_uri?: string;
}

interface CachedAccessToken {
  cacheKey: string;
  accessToken: string;
  expiresAtMs: number;
}

let cachedToken: CachedAccessToken | null = null;

export function isPushProvisioned(env: Partial<Env>): boolean {
  const projectId = env.FCM_PROJECT_ID?.trim() || '';
  const serviceAccountRaw = env.FCM_SERVICE_ACCOUNT_JSON?.trim() || '';
  if (!projectId || !serviceAccountRaw) return false;
  try {
    const parsed = JSON.parse(serviceAccountRaw) as Partial<ServiceAccountConfig>;
    return Boolean(parsed.client_email?.trim() && parsed.private_key?.includes('BEGIN PRIVATE KEY'));
  } catch {
    return false;
  }
}

function base64UrlEncodeBytes(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function base64UrlEncodeString(input: string): string {
  return base64UrlEncodeBytes(new TextEncoder().encode(input));
}

function pemToArrayBuffer(pem: string): ArrayBuffer {
  const cleaned = pem
    .replace(/\\n/g, '\n')
    .replace('-----BEGIN PRIVATE KEY-----', '')
    .replace('-----END PRIVATE KEY-----', '')
    .replace(/\s+/g, '');
  const binary = atob(cleaned);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes.buffer;
}

async function getFcmAccessToken(env: Env): Promise<string | null> {
  if (!isPushProvisioned(env)) return null;
  const projectId = env.FCM_PROJECT_ID!.trim();
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON!.trim()) as ServiceAccountConfig;
  const cacheKey = `${projectId}:${sa.client_email}`;
  const now = Date.now();

  if (cachedToken && cachedToken.cacheKey === cacheKey && cachedToken.expiresAtMs - 60_000 > now) {
    return cachedToken.accessToken;
  }

  const tokenUri = sa.token_uri?.trim() || 'https://oauth2.googleapis.com/token';
  const iat = Math.floor(now / 1000);
  const exp = iat + 3600;

  const header = base64UrlEncodeString(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claim = base64UrlEncodeString(
    JSON.stringify({
      iss: sa.client_email,
      scope: 'https://www.googleapis.com/auth/firebase.messaging',
      aud: tokenUri,
      iat,
      exp,
    })
  );
  const signingInput = `${header}.${claim}`;

  const cryptoKey = await crypto.subtle.importKey(
    'pkcs8',
    pemToArrayBuffer(sa.private_key),
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const signature = await crypto.subtle.sign(
    'RSASSA-PKCS1-v1_5',
    cryptoKey,
    new TextEncoder().encode(signingInput)
  );
  const assertion = `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(signature))}`;

  const res = await fetch(tokenUri, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion,
    }).toString(),
  });

  if (!res.ok) {
    const errText = await res.text().catch(() => '');
    throw new Error(`OAuth2 token exchange failed (${res.status}): ${errText.slice(0, 200)}`);
  }

  const json = (await res.json()) as { access_token?: string; expires_in?: number };
  if (!json.access_token) {
    throw new Error('OAuth2 response missing access_token');
  }

  cachedToken = {
    cacheKey,
    accessToken: json.access_token,
    expiresAtMs: now + Number(json.expires_in || 3600) * 1000,
  };
  return cachedToken.accessToken;
}

export function clearPushTokenCacheForTests(): void {
  cachedToken = null;
}

export type NotificationPrefCategory = 'HOMEWORK' | 'EXAMS' | 'SCHEDULE';

export function resolveNotificationPrefCategory(eventType: string): NotificationPrefCategory {
  const upper = eventType.toUpperCase();
  if (upper.startsWith('EXAM_')) return 'EXAMS';
  if (upper.startsWith('SCHEDULE_')) return 'SCHEDULE';
  return 'HOMEWORK';
}

function buildPrefSqlPredicate(category: NotificationPrefCategory): string {
  switch (category) {
    case 'EXAMS':
      return 'COALESCE(u.notify_exams, 1) = 1';
    case 'SCHEDULE':
      return 'COALESCE(u.notify_schedule, 1) = 1';
    case 'HOMEWORK':
    default:
      return 'COALESCE(u.notify_homework, 1) = 1';
  }
}

function isUserPrefEnabledForCategory(
  row: { notify_homework?: number | null; notify_exams?: number | null; notify_schedule?: number | null },
  category: NotificationPrefCategory
): boolean {
  switch (category) {
    case 'EXAMS':
      return Number(row.notify_exams ?? 1) === 1;
    case 'SCHEDULE':
      return Number(row.notify_schedule ?? 1) === 1;
    case 'HOMEWORK':
    default:
      return Number(row.notify_homework ?? 1) === 1;
  }
}

function isProductionEnv(env?: Partial<Env>): boolean {
  const mode = (env?.ENVIRONMENT || '').trim().toLowerCase();
  return mode !== 'test' && mode !== 'development';
}

function isMissingTableError(error: unknown): boolean {
  const msg = error instanceof Error ? error.message : String(error ?? '');
  return msg.toLowerCase().includes('no such table');
}

export function resolveAndroidChannelForEvent(eventType: string): string {
  switch (eventType.toUpperCase()) {
    case 'HOMEWORK_REMINDER':
      return 'homework_reminders';
    case 'HOMEWORK_RETURNED':
    case 'HOMEWORK_GRADED':
    case 'HOMEWORK_TEACHER_NOTE':
      return 'homework_reviews';
    case 'HOMEWORK_PUBLISHED':
    case 'HOMEWORK_UPDATED':
    case 'HOMEWORK_CLOSED':
    default:
      return 'homework_updates';
  }
}

function classifyFcmHttpError(status: number, bodyText: string): {
  isInvalidToken: boolean;
  isRetryable: boolean;
  errorCode: string;
} {
  let errorCode = `HTTP_${status}`;
  try {
    const parsed = JSON.parse(bodyText) as {
      error?: { status?: string; message?: string; details?: Array<{ errorCode?: string }> };
    };
    const fcmDetailCode = parsed.error?.details?.find(d => d.errorCode)?.errorCode;
    errorCode = fcmDetailCode || parsed.error?.status || errorCode;
  } catch {}

  const upperCode = errorCode.toUpperCase();
  const upperBody = bodyText.toUpperCase();
  const isInvalidToken =
    status === 404 ||
    status === 410 ||
    upperCode.includes('UNREGISTERED') ||
    upperCode.includes('REGISTRATION_TOKEN_NOT_REGISTERED') ||
    upperBody.includes('UNREGISTERED') ||
    (upperCode.includes('INVALID_ARGUMENT') && upperBody.includes('REGISTRATION'));

  const isRetryable = !isInvalidToken && (status === 429 || status >= 500 || status === 408);
  return { isInvalidToken, isRetryable, errorCode };
}

async function recordPushLog(
  db: D1Database,
  entry: {
    id: string;
    notificationId: string | null;
    userId: string;
    deviceId: string | null;
    eventType: string;
    status: string;
    providerMessageId?: string | null;
    errorCode?: string | null;
    errorMessage?: string | null;
    attempts?: number;
    nextRetryAt?: number | null;
    now: number;
  },
  env?: Partial<Env>
): Promise<boolean> {
  try {
    await db.prepare(
      `INSERT INTO push_delivery_log (
         id, notification_id, user_id, device_id, event_type, status,
         provider_message_id, error_code, error_message, attempts, next_retry_at,
         created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         status = excluded.status,
         provider_message_id = excluded.provider_message_id,
         error_code = excluded.error_code,
         error_message = excluded.error_message,
         attempts = excluded.attempts,
         next_retry_at = excluded.next_retry_at,
         updated_at = excluded.updated_at`
    ).bind(
      entry.id,
      entry.notificationId,
      entry.userId,
      entry.deviceId,
      entry.eventType,
      entry.status,
      entry.providerMessageId ?? null,
      entry.errorCode ?? null,
      entry.errorMessage ?? null,
      entry.attempts ?? 1,
      entry.nextRetryAt ?? null,
      entry.now,
      entry.now
    ).run();
    return true;
  } catch (err) {
    console.error('Failed to persist push_delivery_log entry:', entry.id, err);
    if (!isProductionEnv(env) && isMissingTableError(err)) {
      return false;
    }
    throw err;
  }
}

function resolvePushLocalization(opts: {
  language?: string | null;
  titleAr?: string | null;
  bodyAr?: string | null;
  titleEn?: string | null;
  bodyEn?: string | null;
}): { language: 'ar' | 'en'; title: string; body: string } {
  const lang = opts.language?.trim().toLowerCase() === 'en' ? 'en' : 'ar';
  const titleAr = opts.titleAr?.trim() || 'تنوير';
  const bodyAr = opts.bodyAr || '';
  if (lang === 'en') {
    return {
      language: 'en',
      title: opts.titleEn?.trim() || titleAr,
      body: opts.bodyEn?.trim() || bodyAr,
    };
  }
  return { language: 'ar', title: titleAr, body: bodyAr };
}

export async function sendPushToUsers(
  env: Env,
  params: {
    notificationIdsByUser?: Map<string, string>;
    userIds: string[];
    title: string;
    body: string;
    titleEn?: string;
    bodyEn?: string;
    eventType: string;
    homeworkId: string;
    groupId: string;
    now?: number;
  }
): Promise<{
  provisioned: boolean;
  sentCount: number;
  failedCount: number;
  invalidatedCount: number;
  retryScheduledCount: number;
  deviceQueryFailed: boolean;
}> {
  const uniqueUsers = Array.from(new Set(params.userIds.filter(Boolean)));
  if (uniqueUsers.length === 0) {
    return {
      provisioned: isPushProvisioned(env),
      sentCount: 0,
      failedCount: 0,
      invalidatedCount: 0,
      retryScheduledCount: 0,
      deviceQueryFailed: false,
    };
  }

  const now = params.now ?? Date.now();
  if (!isPushProvisioned(env)) {
    return {
      provisioned: false,
      sentCount: 0,
      failedCount: 0,
      invalidatedCount: 0,
      retryScheduledCount: 0,
      deviceQueryFailed: false,
    };
  }

  let accessToken: string | null = null;
  try {
    accessToken = await getFcmAccessToken(env);
  } catch (err) {
    const errMsg = err instanceof Error ? err.message : 'OAuth2 token error';
    console.error('FCM OAuth2 token acquisition failed:', errMsg);
    for (const uid of uniqueUsers) {
      await recordPushLog(env.DB, {
        id: generateId('plog'),
        notificationId: params.notificationIdsByUser?.get(uid) ?? null,
        userId: uid,
        deviceId: null,
        eventType: params.eventType,
        status: 'RETRY_SCHEDULED',
        errorCode: 'OAUTH2_TOKEN_ERROR',
        errorMessage: errMsg.slice(0, 240),
        attempts: 1,
        nextRetryAt: now + 60_000,
        now,
      }, env);
    }
    return {
      provisioned: true,
      sentCount: 0,
      failedCount: uniqueUsers.length,
      invalidatedCount: 0,
      retryScheduledCount: uniqueUsers.length,
      deviceQueryFailed: false,
    };
  }

  if (!accessToken) {
    return {
      provisioned: false,
      sentCount: 0,
      failedCount: 0,
      invalidatedCount: 0,
      retryScheduledCount: 0,
      deviceQueryFailed: false,
    };
  }

  const projectId = env.FCM_PROJECT_ID!.trim();
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;
  const channelId = resolveAndroidChannelForEvent(params.eventType);
  const prefCategory = resolveNotificationPrefCategory(params.eventType);
  const prefPredicate = buildPrefSqlPredicate(prefCategory);

  let sentCount = 0;
  let failedCount = 0;
  let invalidatedCount = 0;
  let retryScheduledCount = 0;

  const placeholders = uniqueUsers.map(() => '?').join(',');
  let deviceRows: Array<{
    device_id: string;
    user_id: string;
    push_token: string;
    effective_lang?: string | null;
  }> = [];
  try {
    const res = await env.DB.prepare(
      `SELECT DISTINCT d.device_id, d.user_id, d.push_token,
              COALESCE(NULLIF(TRIM(d.language), ''), NULLIF(TRIM(u.preferred_language), ''), 'ar') AS effective_lang
       FROM devices d
       JOIN users u ON u.id = d.user_id
       JOIN group_members gm ON gm.user_id = d.user_id AND gm.group_id = ? AND gm.status = 'ACTIVE'
       WHERE d.user_id IN (${placeholders})
         AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND ${prefPredicate}
         AND d.push_token IS NOT NULL
         AND TRIM(d.push_token) != ''`
    ).bind(params.groupId, ...uniqueUsers).all<{
      device_id: string;
      user_id: string;
      push_token: string;
      effective_lang?: string | null;
    }>();
    deviceRows = res.results || [];
  } catch (queryErr) {
    const errMsg = queryErr instanceof Error ? queryErr.message : String(queryErr);
    console.error('FCM D1 device query failed; scheduling user-level retries:', errMsg);
    for (const uid of uniqueUsers) {
      await recordPushLog(env.DB, {
        id: generateId('plog'),
        notificationId: params.notificationIdsByUser?.get(uid) ?? null,
        userId: uid,
        deviceId: null,
        eventType: params.eventType,
        status: 'RETRY_SCHEDULED',
        errorCode: 'DEVICE_QUERY_ERROR',
        errorMessage: errMsg.slice(0, 240),
        attempts: 1,
        nextRetryAt: now + 60_000,
        now,
      }, env);
    }
    return {
      provisioned: true,
      sentCount: 0,
      failedCount: uniqueUsers.length,
      invalidatedCount: 0,
      retryScheduledCount: uniqueUsers.length,
      deviceQueryFailed: true,
    };
  }

  for (const device of deviceRows) {
    const notificationId = params.notificationIdsByUser?.get(device.user_id) ?? '';
    const logId = generateId('plog');
    const localized = resolvePushLocalization({
      language: device.effective_lang,
      titleAr: params.title,
      bodyAr: params.body,
      titleEn: params.titleEn,
      bodyEn: params.bodyEn,
    });
    try {
      const fcmRes = await fetch(endpoint, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${accessToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          message: {
            token: device.push_token,
            data: {
              title: localized.title,
              body: localized.body,
              channelId,
              type: params.eventType,
              homeworkId: params.homeworkId,
              groupId: params.groupId,
              notificationId,
              language: localized.language,
              deepLink: `tanweer://homework/${params.homeworkId}`,
            },
            android: {
              priority: 'HIGH',
            },
          },
        }),
      });

      if (fcmRes.ok) {
        const resJson = (await fcmRes.json().catch(() => ({}))) as { name?: string };
        sentCount++;
        await recordPushLog(env.DB, {
          id: logId,
          notificationId: notificationId || null,
          userId: device.user_id,
          deviceId: device.device_id,
          eventType: params.eventType,
          status: 'SENT',
          providerMessageId: resJson.name ?? null,
          now,
        }, env);
      } else {
        const errBody = await fcmRes.text().catch(() => '');
        const classified = classifyFcmHttpError(fcmRes.status, errBody);
        if (classified.isInvalidToken) {
          invalidatedCount++;
          await env.DB.prepare(
            `UPDATE devices SET push_token = NULL WHERE user_id = ? AND device_id = ? AND push_token = ?`
          ).bind(device.user_id, device.device_id, device.push_token).run();
        } else {
          failedCount++;
          if (classified.isRetryable) retryScheduledCount++;
        }

        await recordPushLog(env.DB, {
          id: logId,
          notificationId: notificationId || null,
          userId: device.user_id,
          deviceId: device.device_id,
          eventType: params.eventType,
          status: classified.isInvalidToken
            ? 'INVALID_TOKEN'
            : classified.isRetryable
              ? 'RETRY_SCHEDULED'
              : 'FAILED',
          errorCode: classified.errorCode,
          errorMessage: errBody.slice(0, 240),
          attempts: 1,
          nextRetryAt: classified.isRetryable ? now + 60_000 : null,
          now,
        }, env);
      }
    } catch (networkErr) {
      failedCount++;
      retryScheduledCount++;
      await recordPushLog(env.DB, {
        id: logId,
        notificationId: notificationId || null,
        userId: device.user_id,
        deviceId: device.device_id,
        eventType: params.eventType,
        status: 'RETRY_SCHEDULED',
        errorCode: 'NETWORK_ERROR',
        errorMessage: (networkErr instanceof Error ? networkErr.message : String(networkErr)).slice(0, 240),
        attempts: 1,
        nextRetryAt: now + 60_000,
        now,
      }, env);
    }
  }

  return {
    provisioned: true,
    sentCount,
    failedCount,
    invalidatedCount,
    retryScheduledCount,
    deviceQueryFailed: false,
  };
}

async function deliverSingleRetryAttempt(opts: {
  env: Env;
  endpoint: string;
  accessToken: string;
  logId: string;
  notificationId: string | null;
  userId: string;
  deviceId: string;
  pushToken: string;
  eventType: string;
  homeworkId: string;
  groupId: string;
  titleAr: string | null;
  bodyAr: string | null;
  titleEn: string | null;
  bodyEn: string | null;
  effectiveLang: string | null;
  attempts: number;
  now: number;
}): Promise<{ sent: boolean; invalidated: boolean }> {
  const {
    env,
    endpoint,
    accessToken,
    logId,
    notificationId,
    userId,
    deviceId,
    pushToken,
    eventType,
    homeworkId,
    groupId,
    attempts,
    now,
  } = opts;
  const localized = resolvePushLocalization({
    language: opts.effectiveLang,
    titleAr: opts.titleAr,
    bodyAr: opts.bodyAr,
    titleEn: opts.titleEn,
    bodyEn: opts.bodyEn,
  });

  try {
    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${accessToken}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        message: {
          token: pushToken,
          data: {
            title: localized.title,
            body: localized.body,
            channelId: resolveAndroidChannelForEvent(eventType),
            type: eventType,
            homeworkId: homeworkId || '',
            groupId: groupId || '',
            notificationId: notificationId || '',
            language: localized.language,
            deepLink: homeworkId ? `tanweer://homework/${homeworkId}` : '',
          },
          android: {
            priority: 'HIGH',
          },
        },
      }),
    });

    if (res.ok) {
      const resJson = (await res.json().catch(() => ({}))) as { name?: string };
      await recordPushLog(env.DB, {
        id: logId,
        notificationId,
        userId,
        deviceId,
        eventType,
        status: 'SENT',
        providerMessageId: resJson.name ?? null,
        attempts,
        nextRetryAt: null,
        now,
      }, env);
      return { sent: true, invalidated: false };
    }

    const errBody = await res.text().catch(() => '');
    const classified = classifyFcmHttpError(res.status, errBody);
    if (classified.isInvalidToken) {
      await env.DB.prepare(
        `UPDATE devices SET push_token = NULL WHERE user_id = ? AND device_id = ? AND push_token = ?`
      ).bind(userId, deviceId, pushToken).run();
    }
    const backoffMs = 60_000 * Math.pow(2, Math.min(attempts - 1, 5));
    await recordPushLog(env.DB, {
      id: logId,
      notificationId,
      userId,
      deviceId,
      eventType,
      status: classified.isInvalidToken
        ? 'INVALID_TOKEN'
        : classified.isRetryable && attempts < 5
          ? 'RETRY_SCHEDULED'
          : 'FAILED',
      errorCode: classified.errorCode,
      errorMessage: errBody.slice(0, 240),
      attempts,
      nextRetryAt: classified.isRetryable && attempts < 5 ? now + backoffMs : null,
      now,
    }, env);
    return { sent: false, invalidated: classified.isInvalidToken };
  } catch (err) {
    const backoffMs = 60_000 * Math.pow(2, Math.min(attempts - 1, 5));
    await recordPushLog(env.DB, {
      id: logId,
      notificationId,
      userId,
      deviceId,
      eventType,
      status: attempts < 5 ? 'RETRY_SCHEDULED' : 'FAILED',
      errorCode: 'NETWORK_ERROR',
      errorMessage: (err instanceof Error ? err.message : String(err)).slice(0, 240),
      attempts,
      nextRetryAt: attempts < 5 ? now + backoffMs : null,
      now,
    }, env);
    return { sent: false, invalidated: false };
  }
}

export async function retryPendingPushDeliveries(
  env: Env,
  limit = 25
): Promise<{
  processed: number;
  sentCount: number;
  invalidatedCount: number;
  failedCount: number;
  skippedByPreferenceCount: number;
}> {
  if (!isPushProvisioned(env)) {
    return { processed: 0, sentCount: 0, invalidatedCount: 0, failedCount: 0, skippedByPreferenceCount: 0 };
  }

  let accessToken: string | null = null;
  try {
    accessToken = await getFcmAccessToken(env);
  } catch (err) {
    console.error('retryPendingPushDeliveries OAuth2 token acquisition failed:', err);
    throw err;
  }
  if (!accessToken) {
    return { processed: 0, sentCount: 0, invalidatedCount: 0, failedCount: 0, skippedByPreferenceCount: 0 };
  }

  const now = Date.now();
  const rows = (await env.DB.prepare(
    `SELECT p.id, p.notification_id, p.user_id, p.device_id, p.event_type, p.attempts,
            n.title, n.body, n.title_en, n.body_en, n.related_id AS homework_id, n.group_id,
            d.push_token,
            COALESCE(u.status, 'ACTIVE') AS user_status,
            COALESCE(u.notify_homework, 1) AS notify_homework,
            COALESCE(u.notify_exams, 1) AS notify_exams,
            COALESCE(u.notify_schedule, 1) AS notify_schedule,
            COALESCE(NULLIF(TRIM(d.language), ''), NULLIF(TRIM(u.preferred_language), ''), 'ar') AS effective_lang
     FROM push_delivery_log p
     JOIN user_notifications n ON n.id = p.notification_id
     JOIN users u ON u.id = p.user_id
     LEFT JOIN devices d ON d.device_id = p.device_id AND d.user_id = p.user_id
     WHERE p.status = 'RETRY_SCHEDULED'
       AND p.attempts < 5
       AND (p.next_retry_at IS NULL OR p.next_retry_at <= ?)
     ORDER BY p.next_retry_at ASC
     LIMIT ?`
  ).bind(now, limit).all<any>()).results || [];

  const projectId = env.FCM_PROJECT_ID!.trim();
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;

  let sentCount = 0;
  let invalidatedCount = 0;
  let failedCount = 0;
  let skippedByPreferenceCount = 0;

  for (const row of rows) {
    const nextAttempts = Number(row.attempts || 1) + 1;
    const userActive = String(row.user_status || 'ACTIVE').toUpperCase() === 'ACTIVE';
    if (!userActive) {
      failedCount++;
      await recordPushLog(env.DB, {
        id: row.id,
        notificationId: row.notification_id,
        userId: row.user_id,
        deviceId: row.device_id,
        eventType: row.event_type,
        status: 'FAILED',
        errorCode: 'USER_DISABLED',
        errorMessage: 'Account is no longer active.',
        attempts: nextAttempts,
        nextRetryAt: null,
        now,
      }, env);
      continue;
    }

    const prefCategory = resolveNotificationPrefCategory(row.event_type || '');
    if (!isUserPrefEnabledForCategory(row, prefCategory)) {
      skippedByPreferenceCount++;
      await recordPushLog(env.DB, {
        id: row.id,
        notificationId: row.notification_id,
        userId: row.user_id,
        deviceId: row.device_id,
        eventType: row.event_type,
        status: 'SKIPPED_PREFERENCE',
        errorCode: 'NOTIFICATION_PREFERENCE_DISABLED',
        errorMessage: `User disabled ${prefCategory} notifications.`,
        attempts: nextAttempts,
        nextRetryAt: null,
        now,
      }, env);
      continue;
    }

    if (row.group_id) {
      const member = await env.DB.prepare(
        `SELECT 1 AS ok FROM group_members WHERE user_id = ? AND group_id = ? AND status = 'ACTIVE' LIMIT 1`
      ).bind(row.user_id, row.group_id).first<{ ok: number }>();
      if (!member) {
        failedCount++;
        await recordPushLog(env.DB, {
          id: row.id,
          notificationId: row.notification_id,
          userId: row.user_id,
          deviceId: row.device_id,
          eventType: row.event_type,
          status: 'FAILED',
          errorCode: 'MEMBERSHIP_REVOKED',
          errorMessage: 'User is no longer an active member of this group.',
          attempts: nextAttempts,
          nextRetryAt: null,
          now,
        }, env);
        continue;
      }
    }

    if (!row.device_id) {
      const activeDevices = (await env.DB.prepare(
        `SELECT DISTINCT d.device_id, d.push_token,
                COALESCE(NULLIF(TRIM(d.language), ''), NULLIF(TRIM(u.preferred_language), ''), 'ar') AS effective_lang
         FROM devices d
         JOIN users u ON u.id = d.user_id
         WHERE d.user_id = ?
           AND d.push_token IS NOT NULL
           AND TRIM(d.push_token) != ''`
      ).bind(row.user_id).all<{ device_id: string; push_token: string; effective_lang?: string | null }>()).results || [];

      if (activeDevices.length === 0) {
        failedCount++;
        await recordPushLog(env.DB, {
          id: row.id,
          notificationId: row.notification_id,
          userId: row.user_id,
          deviceId: null,
          eventType: row.event_type,
          status: 'FAILED',
          errorCode: 'NO_ACTIVE_DEVICE',
          errorMessage: 'No active registered push token for user.',
          attempts: nextAttempts,
          nextRetryAt: null,
          now,
        }, env);
        continue;
      }

      let fannedSent = 0;
      for (const dev of activeDevices) {
        const outcome = await deliverSingleRetryAttempt({
          env,
          endpoint,
          accessToken,
          logId: generateId('plog'),
          notificationId: row.notification_id,
          userId: row.user_id,
          deviceId: dev.device_id,
          pushToken: dev.push_token,
          eventType: row.event_type,
          homeworkId: row.homework_id || '',
          groupId: row.group_id || '',
          titleAr: row.title || 'تنوير',
          bodyAr: row.body || '',
          titleEn: row.title_en ?? null,
          bodyEn: row.body_en ?? null,
          effectiveLang: dev.effective_lang ?? row.effective_lang ?? 'ar',
          attempts: 1,
          now,
        });
        if (outcome.sent) {
          sentCount++;
          fannedSent++;
        } else if (!outcome.invalidated) {
          failedCount++;
        }
        if (outcome.invalidated) invalidatedCount++;
      }

      await recordPushLog(env.DB, {
        id: row.id,
        notificationId: row.notification_id,
        userId: row.user_id,
        deviceId: null,
        eventType: row.event_type,
        status: fannedSent > 0 ? 'SENT' : 'FAILED',
        providerMessageId: fannedSent > 0 ? 'fanout' : null,
        errorCode: fannedSent > 0 ? null : 'FANOUT_DEVICE_FAILED',
        attempts: nextAttempts,
        nextRetryAt: null,
        now,
      }, env);
      continue;
    }

    if (!row.push_token || !String(row.push_token).trim()) {
      failedCount++;
      await recordPushLog(env.DB, {
        id: row.id,
        notificationId: row.notification_id,
        userId: row.user_id,
        deviceId: row.device_id,
        eventType: row.event_type,
        status: 'FAILED',
        errorCode: 'NO_ACTIVE_DEVICE',
        errorMessage: 'Device push token was cleared.',
        attempts: nextAttempts,
        nextRetryAt: null,
        now,
      }, env);
      continue;
    }

    const outcome = await deliverSingleRetryAttempt({
      env,
      endpoint,
      accessToken,
      logId: row.id,
      notificationId: row.notification_id,
      userId: row.user_id,
      deviceId: row.device_id,
      pushToken: row.push_token,
      eventType: row.event_type,
      homeworkId: row.homework_id || '',
      groupId: row.group_id || '',
      titleAr: row.title || 'تنوير',
      bodyAr: row.body || '',
      titleEn: row.title_en ?? null,
      bodyEn: row.body_en ?? null,
      effectiveLang: row.effective_lang ?? 'ar',
      attempts: nextAttempts,
      now,
    });
    if (outcome.sent) {
      sentCount++;
    } else if (!outcome.invalidated) {
      failedCount++;
    }
    if (outcome.invalidated) invalidatedCount++;
  }

  return {
    processed: rows.length,
    sentCount,
    invalidatedCount,
    failedCount,
    skippedByPreferenceCount,
  };
}
