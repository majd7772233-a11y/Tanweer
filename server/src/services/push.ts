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
  }
): Promise<void> {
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
  } catch {
    // Ignore when push_delivery_log is absent in lightweight unit test doubles
  }
}

export async function sendPushToUsers(
  env: Env,
  params: {
    notificationIdsByUser?: Map<string, string>;
    userIds: string[];
    title: string;
    body: string;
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
}> {
  const uniqueUsers = Array.from(new Set(params.userIds.filter(Boolean)));
  if (uniqueUsers.length === 0) {
    return {
      provisioned: isPushProvisioned(env),
      sentCount: 0,
      failedCount: 0,
      invalidatedCount: 0,
      retryScheduledCount: 0,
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
    };
  }

  let accessToken: string | null = null;
  try {
    accessToken = await getFcmAccessToken(env);
  } catch (err) {
    const errMsg = err instanceof Error ? err.message : 'OAuth2 token error';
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
      });
    }
    return {
      provisioned: true,
      sentCount: 0,
      failedCount: uniqueUsers.length,
      invalidatedCount: 0,
      retryScheduledCount: uniqueUsers.length,
    };
  }

  if (!accessToken) {
    return {
      provisioned: false,
      sentCount: 0,
      failedCount: 0,
      invalidatedCount: 0,
      retryScheduledCount: 0,
    };
  }

  const projectId = env.FCM_PROJECT_ID!.trim();
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;
  const channelId = resolveAndroidChannelForEvent(params.eventType);

  let sentCount = 0;
  let failedCount = 0;
  let invalidatedCount = 0;
  let retryScheduledCount = 0;

  const placeholders = uniqueUsers.map(() => '?').join(',');
  let deviceRows: Array<{ device_id: string; user_id: string; push_token: string }> = [];
  try {
    const res = await env.DB.prepare(
      `SELECT DISTINCT d.device_id, d.user_id, d.push_token
       FROM devices d
       JOIN users u ON u.id = d.user_id
       JOIN group_members gm ON gm.user_id = d.user_id AND gm.group_id = ? AND gm.status = 'ACTIVE'
       WHERE d.user_id IN (${placeholders})
         AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND d.push_token IS NOT NULL
         AND TRIM(d.push_token) != ''`
    ).bind(params.groupId, ...uniqueUsers).all<{
      device_id: string;
      user_id: string;
      push_token: string;
    }>();
    deviceRows = res.results || [];
  } catch {
    deviceRows = [];
  }

  for (const device of deviceRows) {
    const notificationId = params.notificationIdsByUser?.get(device.user_id) ?? '';
    const logId = generateId('plog');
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
            notification: {
              title: params.title,
              body: params.body,
            },
            data: {
              type: params.eventType,
              homeworkId: params.homeworkId,
              groupId: params.groupId,
              notificationId,
              deepLink: `tanweer://homework/${params.homeworkId}`,
            },
            android: {
              priority: 'HIGH',
              notification: {
                channel_id: channelId,
                sound: 'default',
              },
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
        });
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
        });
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
      });
    }
  }

  return {
    provisioned: true,
    sentCount,
    failedCount,
    invalidatedCount,
    retryScheduledCount,
  };
}

export async function retryPendingPushDeliveries(
  env: Env,
  limit = 25
): Promise<{ processed: number; sentCount: number; invalidatedCount: number }> {
  if (!isPushProvisioned(env)) {
    return { processed: 0, sentCount: 0, invalidatedCount: 0 };
  }

  const accessToken = await getFcmAccessToken(env);
  if (!accessToken) {
    return { processed: 0, sentCount: 0, invalidatedCount: 0 };
  }

  const now = Date.now();
  const rows = (await env.DB.prepare(
    `SELECT p.id, p.notification_id, p.user_id, p.device_id, p.event_type, p.attempts,
            n.title, n.body, n.related_id AS homework_id, n.group_id,
            d.push_token
     FROM push_delivery_log p
     JOIN user_notifications n ON n.id = p.notification_id
     JOIN devices d ON d.device_id = p.device_id AND d.user_id = p.user_id
     WHERE p.status = 'RETRY_SCHEDULED'
       AND p.attempts < 5
       AND (p.next_retry_at IS NULL OR p.next_retry_at <= ?)
       AND d.push_token IS NOT NULL
       AND TRIM(d.push_token) != ''
     ORDER BY p.next_retry_at ASC
     LIMIT ?`
  ).bind(now, limit).all<any>()).results || [];

  const projectId = env.FCM_PROJECT_ID!.trim();
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;

  let sentCount = 0;
  let invalidatedCount = 0;

  for (const row of rows) {
    const nextAttempts = Number(row.attempts || 1) + 1;
    try {
      const res = await fetch(endpoint, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${accessToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          message: {
            token: row.push_token,
            notification: {
              title: row.title || 'تنوير',
              body: row.body || '',
            },
            data: {
              type: row.event_type,
              homeworkId: row.homework_id || '',
              groupId: row.group_id || '',
              notificationId: row.notification_id || '',
              deepLink: row.homework_id ? `tanweer://homework/${row.homework_id}` : '',
            },
            android: {
              priority: 'HIGH',
              notification: {
                channel_id: resolveAndroidChannelForEvent(row.event_type),
                sound: 'default',
              },
            },
          },
        }),
      });

      if (res.ok) {
        const resJson = (await res.json().catch(() => ({}))) as { name?: string };
        sentCount++;
        await recordPushLog(env.DB, {
          id: row.id,
          notificationId: row.notification_id,
          userId: row.user_id,
          deviceId: row.device_id,
          eventType: row.event_type,
          status: 'SENT',
          providerMessageId: resJson.name ?? null,
          attempts: nextAttempts,
          nextRetryAt: null,
          now,
        });
      } else {
        const errBody = await res.text().catch(() => '');
        const classified = classifyFcmHttpError(res.status, errBody);
        if (classified.isInvalidToken) {
          invalidatedCount++;
          await env.DB.prepare(
            `UPDATE devices SET push_token = NULL WHERE user_id = ? AND device_id = ? AND push_token = ?`
          ).bind(row.user_id, row.device_id, row.push_token).run();
        }
        const backoffMs = 60_000 * Math.pow(2, Math.min(nextAttempts - 1, 5));
        await recordPushLog(env.DB, {
          id: row.id,
          notificationId: row.notification_id,
          userId: row.user_id,
          deviceId: row.device_id,
          eventType: row.event_type,
          status: classified.isInvalidToken
            ? 'INVALID_TOKEN'
            : classified.isRetryable && nextAttempts < 5
              ? 'RETRY_SCHEDULED'
              : 'FAILED',
          errorCode: classified.errorCode,
          errorMessage: errBody.slice(0, 240),
          attempts: nextAttempts,
          nextRetryAt: classified.isRetryable && nextAttempts < 5 ? now + backoffMs : null,
          now,
        });
      }
    } catch (err) {
      const backoffMs = 60_000 * Math.pow(2, Math.min(nextAttempts - 1, 5));
      await recordPushLog(env.DB, {
        id: row.id,
        notificationId: row.notification_id,
        userId: row.user_id,
        deviceId: row.device_id,
        eventType: row.event_type,
        status: nextAttempts < 5 ? 'RETRY_SCHEDULED' : 'FAILED',
        errorCode: 'NETWORK_ERROR',
        errorMessage: (err instanceof Error ? err.message : String(err)).slice(0, 240),
        attempts: nextAttempts,
        nextRetryAt: nextAttempts < 5 ? now + backoffMs : null,
        now,
      });
    }
  }

  return {
    processed: rows.length,
    sentCount,
    invalidatedCount,
  };
}
