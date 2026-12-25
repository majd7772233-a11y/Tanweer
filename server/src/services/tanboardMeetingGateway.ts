/**
 * TanBoardMeetingGateway
 *
 * Official middleware linking Tanweer's authenticated identity, live roles,
 * groups, teacher assignments, and saved boards to the official external
 * whiteboard sharing service:
 *   https://spahboard-meeting.ninjascribe.workers.dev
 *
 * HONEST EXTERNAL LIMITATION & OWNERSHIP BOUNDARY:
 * The live external `/share?room=<CODE>` page (307 target of `/share.html`)
 * uses Firebase Realtime Database client-side and does NOT validate Tanweer
 * JWTs or Tanweer permissions. Therefore:
 * - Tanweer is responsible strictly for authenticating user identity, verifying
 *   active group membership and teacher assignments, gating access to the
 *   external room link, and recording join requests (raw room codes/URLs are
 *   never listed to unjoined students and are released only via
 *   `POST /api/v1/tanboard/sessions/:id/join`).
 * - Spahboard is the sole owner of sharing modes (`VIEW_ONLY`, `INTERACTIVE`,
 *   `COLLABORATIVE`), drawing permissions inside external rooms, and external
 *   room lifecycle. Tanweer rejects legacy mode changes and legacy drawing ops
 *   (`POST`/`GET /sessions/:id/ops`) on external rooms with HTTP 409.
 * - External frame-ancestors CSP excludes `appassets.androidplatform.net`, so
 *   joining loads the official URL top-level inside the isolated WebView container.
 */

export const OFFICIAL_SHARE_PROVIDER = 'spahboard-meeting';
export const OFFICIAL_SHARE_HOST = 'spahboard-meeting.ninjascribe.workers.dev';
export const OFFICIAL_SHARE_ENTRY_URL = `https://${OFFICIAL_SHARE_HOST}/share.html`;
export const DEFAULT_SESSION_TTL_MS = 4 * 60 * 60 * 1000; // 4 hours
export const UNIFIED_MAX_SNAPSHOT_BYTES = 512 * 1024; // 512 KiB across JS, Android & Server

const ROOM_CODE_REGEX = /^[A-Z0-9][A-Z0-9_-]{2,39}$/;

export interface ValidatedExternalRoom {
  provider: typeof OFFICIAL_SHARE_PROVIDER;
  roomCode: string;
  shareUrl: string;
}

export interface GatewayCapabilities {
  provider: typeof OFFICIAL_SHARE_PROVIDER;
  host: string;
  requiresTopLevelLoad: true;
  externalEnforcesTanweerJwt: false;
  externalOwnsShareModes: true;
  externalOwnsRoomLifecycle: true;
  externalSyncsLocalSnapshot: false;
  modePolicy: string;
  lifecycleNote: string;
}

export function getGatewayCapabilities(): GatewayCapabilities {
  return {
    provider: OFFICIAL_SHARE_PROVIDER,
    host: OFFICIAL_SHARE_HOST,
    requiresTopLevelLoad: true,
    externalEnforcesTanweerJwt: false,
    externalOwnsShareModes: true,
    externalOwnsRoomLifecycle: true,
    externalSyncsLocalSnapshot: false,
    modePolicy: 'Sharing modes (VIEW_ONLY, INTERACTIVE, COLLABORATIVE) are controlled solely inside the official Spahboard interface; Tanweer does not read, override, or enforce them.',
    lifecycleNote: 'Closing or expiring a record in Tanweer only hides the link from Tanweer student lists; it does not close the external Spahboard room.',
  };
}

/**
 * Validates and normalizes an external room code and/or share URL strictly
 * against `https://spahboard-meeting.ninjascribe.workers.dev` (`/share` or `/share.html`).
 */
export function extractAndValidateExternalRoom(
  rawRoomCode?: unknown,
  rawShareUrl?: unknown
): { ok: true; value: ValidatedExternalRoom } | { ok: false; code: string; message: string } {
  let code = typeof rawRoomCode === 'string'
    ? rawRoomCode.replace(/^room_/i, '').trim().toUpperCase()
    : '';

  if (typeof rawShareUrl === 'string' && rawShareUrl.trim().length > 0) {
    let parsed: URL;
    try {
      parsed = new URL(rawShareUrl.trim());
    } catch {
      return {
        ok: false,
        code: 'INVALID_EXTERNAL_URL',
        message: 'رابط غرفة المشاركة الخارجية غير صالح.',
      };
    }

    if (parsed.protocol !== 'https:' || parsed.hostname.toLowerCase() !== OFFICIAL_SHARE_HOST) {
      return {
        ok: false,
        code: 'UNTRUSTED_SHARE_HOST',
        message: 'يُسمح فقط بروابط خدمة المشاركة الرسمية المعتمدة.',
      };
    }

    const pathname = parsed.pathname.toLowerCase();
    if (pathname !== '/share' && pathname !== '/share.html') {
      return {
        ok: false,
        code: 'INVALID_EXTERNAL_PATH',
        message: 'مسار رابط المشاركة الخارجية غير مسموح به.',
      };
    }

    const urlCode = (parsed.searchParams.get('room') || '').replace(/^room_/i, '').trim().toUpperCase();
    if (code && urlCode && code !== urlCode) {
      return {
        ok: false,
        code: 'ROOM_CODE_MISMATCH',
        message: 'رمز الغرفة لا يطابق الرابط المرسل.',
      };
    }
    if (!code) code = urlCode;
  }

  if (!code || !ROOM_CODE_REGEX.test(code)) {
    return {
      ok: false,
      code: 'INVALID_ROOM_CODE',
      message: 'رمز غرفة المشاركة الخارجية غير صالح.',
    };
  }

  return {
    ok: true,
    value: {
      provider: OFFICIAL_SHARE_PROVIDER,
      roomCode: code,
      shareUrl: buildCanonicalShareUrl(code),
    },
  };
}

export function buildCanonicalShareUrl(roomCode: string): string {
  return `${OFFICIAL_SHARE_ENTRY_URL}?room=${encodeURIComponent(roomCode.trim().toUpperCase())}`;
}

/**
 * Derives authoritative teacher and group display names directly from D1.
 * Never trusts client-provided names or roles.
 */
export async function resolveServerSessionMetadata(
  userId: string,
  groupId: string,
  db: D1Database
): Promise<{ teacherName: string; groupName: string }> {
  let teacherName = '';
  let groupName = '';

  try {
    const userRow = await db.prepare(
      `SELECT full_name FROM users WHERE id = ? LIMIT 1`
    ).bind(userId).first<{ full_name?: string | null }>();
    teacherName = (userRow?.full_name || '').trim();
  } catch {
    teacherName = '';
  }

  try {
    const groupRow = await db.prepare(
      `SELECT name FROM groups WHERE id = ? LIMIT 1`
    ).bind(groupId).first<{ name?: string | null }>();
    groupName = (groupRow?.name || '').trim();
  } catch {
    groupName = '';
  }

  return { teacherName, groupName };
}

/**
 * Marks active sessions whose `expires_at` has passed as `'EXPIRED'`.
 */
export async function expireStaleTanBoardSessions(db: D1Database, now = Date.now()): Promise<void> {
  await db.prepare(
    `UPDATE tanboard_share_sessions
     SET status = 'EXPIRED', closed_at = COALESCE(closed_at, ?), updated_at = ?
     WHERE status = 'ACTIVE' AND expires_at IS NOT NULL AND expires_at <= ?`
  ).bind(now, now, now).run();
}

/**
 * Lightweight reachability check for the official external share service.
 * Never throws; returns `{ reachable: false, error }` when offline or blocked.
 */
export async function probeExternalShareService(
  shareUrl: string,
  timeoutMs = 3500
): Promise<{ reachable: boolean; statusCode?: number; error?: string }> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(shareUrl, {
      method: 'GET',
      redirect: 'manual',
      signal: controller.signal,
    });
    const ok = res.status >= 200 && res.status < 400;
    return { reachable: ok, statusCode: res.status };
  } catch (err) {
    return {
      reachable: false,
      error: err instanceof Error ? err.message : 'EXTERNAL_PROBE_FAILED',
    };
  } finally {
    clearTimeout(timer);
  }
}
