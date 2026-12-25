import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role } from '../lib/roles';
import {
  authorizeTeacherAccessAnySubjectInGroup,
  authorizeTeacherForSubject,
  canonicalSubjectId,
  isLiveActiveUser,
} from './homeworkAuth';
import {
  DEFAULT_SESSION_TTL_MS,
  OFFICIAL_SHARE_PROVIDER,
  UNIFIED_MAX_SNAPSHOT_BYTES,
  expireStaleTanBoardSessions,
  extractAndValidateExternalRoom,
  getGatewayCapabilities,
  resolveServerSessionMetadata,
} from './tanboardMeetingGateway';

export type TanBoardShareMode = 'VIEW_ONLY' | 'INTERACTIVE' | 'COLLABORATIVE';
export type TanBoardSessionStatus = 'ACTIVE' | 'CLOSED' | 'EXPIRED';

const VALID_SHARE_MODES = new Set<TanBoardShareMode>(['VIEW_ONLY', 'INTERACTIVE', 'COLLABORATIVE']);
const MAX_TITLE_LENGTH = 120;
const MAX_SNAPSHOT_BYTES = UNIFIED_MAX_SNAPSHOT_BYTES;
const MAX_OP_PAYLOAD_BYTES = 64 * 1024;
const MAX_OPS_BATCH = 50;

interface BoardRow {
  id: string;
  owner_id: string;
  group_id: string | null;
  subject_id: string | null;
  title: string;
  snapshot_json: string;
  page_count: number;
  version: number;
  is_archived: number;
  created_at: number;
  updated_at: number;
}

interface SessionRow {
  id: string;
  board_id: string;
  group_id: string;
  subject_id: string;
  host_user_id: string;
  teacher_name?: string | null;
  group_name?: string | null;
  mode: TanBoardShareMode | null;
  status: TanBoardSessionStatus;
  join_code: string;
  external_provider?: string | null;
  external_room_code?: string | null;
  external_share_url?: string | null;
  last_seq: number;
  expires_at?: number | null;
  created_at: number;
  closed_at: number | null;
  updated_at: number;
}

function normalizeTitle(raw: unknown): string {
  const trimmed = typeof raw === 'string' ? raw.trim().replace(/\s+/g, ' ') : '';
  return trimmed.slice(0, MAX_TITLE_LENGTH);
}

function generateJoinCode(): string {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  let code = '';
  for (let i = 0; i < 6; i++) {
    code += alphabet[bytes[i] % alphabet.length];
  }
  return code;
}

function byteLength(value: string): number {
  return new TextEncoder().encode(value).length;
}

function mapBoard(row: BoardRow, includeSnapshot = true) {
  return {
    id: row.id,
    ownerId: row.owner_id,
    groupId: row.group_id,
    subjectId: row.subject_id,
    title: row.title,
    ...(includeSnapshot ? { snapshotJson: row.snapshot_json } : {}),
    pageCount: Number(row.page_count || 1),
    version: Number(row.version || 1),
    isArchived: Number(row.is_archived || 0) === 1,
    createdAt: Number(row.created_at),
    updatedAt: Number(row.updated_at),
  };
}

function mapSession(row: SessionRow, includeExternalAccess = false) {
  return {
    id: row.id,
    boardId: row.board_id,
    groupId: row.group_id,
    subjectId: row.subject_id,
    hostUserId: row.host_user_id,
    teacherName: row.teacher_name || '',
    groupName: row.group_name || '',
    mode: row.mode,
    status: row.status,
    joinCode: row.join_code,
    externalProvider: row.external_provider || OFFICIAL_SHARE_PROVIDER,
    ...(includeExternalAccess
      ? {
          externalRoomCode: row.external_room_code ?? null,
          externalShareUrl: row.external_share_url ?? null,
        }
      : {}),
    lastSeq: Number(row.last_seq || 0),
    expiresAt: row.expires_at ?? null,
    createdAt: Number(row.created_at),
    closedAt: row.closed_at ?? null,
    updatedAt: Number(row.updated_at),
  };
}

async function isActiveGroupMember(userId: string, groupId: string, db: D1Database): Promise<boolean> {
  const row = await db.prepare(
    `SELECT 1 AS ok FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' LIMIT 1`
  ).bind(groupId, userId).first<{ ok: number }>();
  return !!row;
}

async function canReadBoard(user: UserContext, board: BoardRow, db: D1Database): Promise<boolean> {
  const live = await isLiveActiveUser(user.userId, db);
  if (!live.ok) return false;
  if (live.role === Role.ADMIN || live.role === Role.SYSTEM_OWNER) return true;
  if (board.owner_id === user.userId) return true;

  if (board.group_id) {
    const member = await isActiveGroupMember(user.userId, board.group_id, db);
    if (!member) return false;

    if (live.role === Role.TEACHER) {
      if (board.subject_id) {
        const scope = await authorizeTeacherForSubject(user, board.group_id, board.subject_id, db, {
          allowAdminOverride: false,
        });
        if (scope.authorized) return true;
      } else {
        const anySub = await authorizeTeacherAccessAnySubjectInGroup(user, board.group_id, db);
        if (anySub) return true;
      }
    }

    const activeShare = await db.prepare(
      `SELECT 1 AS ok FROM tanboard_share_sessions
       WHERE board_id = ? AND group_id = ? AND status = 'ACTIVE' LIMIT 1`
    ).bind(board.id, board.group_id).first<{ ok: number }>();
    if (activeShare) return true;
  }

  return false;
}

async function canWriteBoard(user: UserContext, board: BoardRow, db: D1Database): Promise<{ ok: boolean; error?: Response }> {
  const live = await isLiveActiveUser(user.userId, db);
  if (!live.ok) {
    return { ok: false, error: errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403) };
  }
  if (live.role === Role.ADMIN || live.role === Role.SYSTEM_OWNER) return { ok: true };
  if (board.owner_id === user.userId) return { ok: true };

  if (board.group_id && live.role === Role.TEACHER && board.subject_id) {
    const scope = await authorizeTeacherForSubject(user, board.group_id, board.subject_id, db, {
      allowAdminOverride: false,
    });
    if (scope.authorized) return { ok: true };
  }

  if (board.group_id) {
    const member = await isActiveGroupMember(user.userId, board.group_id, db);
    if (member) {
      // Only legacy INTERNAL (non-external) sessions use Tanweer's stored mode to gate snapshot edits.
      // External Spahboard gateway rooms never carry Tanweer-enforced draw permissions.
      const editableSession = await db.prepare(
        `SELECT mode FROM tanboard_share_sessions
         WHERE board_id = ? AND group_id = ? AND status = 'ACTIVE' AND external_room_code IS NULL
         ORDER BY updated_at DESC LIMIT 1`
      ).bind(board.id, board.group_id).first<{ mode: TanBoardShareMode | null }>();
      if (editableSession && (editableSession.mode === 'INTERACTIVE' || editableSession.mode === 'COLLABORATIVE')) {
        return { ok: true };
      }
      if (editableSession && editableSession.mode === 'VIEW_ONLY') {
        return {
          ok: false,
          error: errorResponse('FORBIDDEN_VIEW_ONLY', 'هذه السبورة في وضع العرض فقط ولا يمكن تعديلها.', 403),
        };
      }
    }
  }

  return { ok: false, error: errorResponse('FORBIDDEN', 'لا تملك صلاحية تعديل هذه السبورة.', 403) };
}

async function canHostManageSession(user: UserContext, session: SessionRow, db: D1Database): Promise<boolean> {
  const live = await isLiveActiveUser(user.userId, db);
  if (!live.ok) return false;
  if (live.role === Role.ADMIN || live.role === Role.SYSTEM_OWNER) return true;
  if (session.host_user_id !== user.userId) return false;
  if (live.role !== Role.TEACHER) return false;
  const scope = await authorizeTeacherForSubject(user, session.group_id, session.subject_id, db, {
    allowAdminOverride: false,
  });
  return scope.authorized;
}

async function parseJsonBody<T>(request: Request): Promise<T | null> {
  try {
    return (await request.json()) as T;
  } catch {
    return null;
  }
}

export async function handleListTanBoards(user: UserContext, request: Request, env: Env): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }

  const now = Date.now();
  await expireStaleTanBoardSessions(env.DB, now);

  const url = new URL(request.url);
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || null;

  const ownRows = await env.DB.prepare(
    `SELECT * FROM tanboard_boards
     WHERE owner_id = ? AND is_archived = 0
     ${groupIdFilter ? 'AND group_id = ?' : ''}
     ORDER BY updated_at DESC
     LIMIT 100`
  ).bind(...(groupIdFilter ? [user.userId, groupIdFilter] : [user.userId])).all<BoardRow>();

  const sharedRows = await env.DB.prepare(
    `SELECT b.*, s.id AS session_id, s.mode AS share_mode, s.join_code AS share_join_code,
            s.host_user_id AS share_host_id, s.teacher_name AS share_teacher_name,
            s.group_name AS share_group_name, s.status AS share_status,
            s.external_provider AS share_external_provider
     FROM tanboard_share_sessions s
     JOIN tanboard_boards b ON b.id = s.board_id
     JOIN group_members gm ON gm.group_id = s.group_id AND gm.user_id = ? AND gm.status = 'ACTIVE'
     WHERE s.status = 'ACTIVE' AND b.is_archived = 0
     ${groupIdFilter ? 'AND s.group_id = ?' : ''}
     ORDER BY s.updated_at DESC
     LIMIT 50`
  ).bind(...(groupIdFilter ? [user.userId, groupIdFilter] : [user.userId])).all<
    BoardRow & {
      session_id: string;
      share_mode: TanBoardShareMode | null;
      share_join_code: string;
      share_host_id: string;
      share_teacher_name: string | null;
      share_group_name: string | null;
      share_status: TanBoardSessionStatus;
      share_external_provider: string | null;
    }
  >();

  return jsonResponse({
    boards: (ownRows.results || []).map(row => mapBoard(row, false)),
    sharedSessions: (sharedRows.results || []).map(row => ({
      board: mapBoard(row, false),
      sessionId: row.session_id,
      mode: row.share_mode,
      status: row.share_status,
      joinCode: row.share_join_code,
      hostUserId: row.share_host_id,
      teacherName: row.share_teacher_name || '',
      groupName: row.share_group_name || '',
      externalProvider: row.share_external_provider || OFFICIAL_SHARE_PROVIDER,
      joinWithoutCode: true,
    })),
    gateway: getGatewayCapabilities(),
  });
}

export async function handleCreateTanBoard(user: UserContext, request: Request, env: Env): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }

  const body = await parseJsonBody<{
    title?: string;
    groupId?: string | null;
    subjectId?: string | null;
    snapshotJson?: string;
    pageCount?: number;
  }>(request);
  if (!body) {
    return errorResponse('INVALID_JSON', 'بيانات الطلب غير صالحة.', 400);
  }

  const title = normalizeTitle(body.title);
  if (!title) {
    return errorResponse('INVALID_TITLE', 'يرجى إدخال عنوان صالح للسبورة.', 400);
  }

  const groupId = body.groupId?.trim() || null;
  const subjectId = body.subjectId?.trim() ? canonicalSubjectId(body.subjectId.trim()) : null;

  if (groupId) {
    const member = await isActiveGroupMember(user.userId, groupId, env.DB);
    if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
      return errorResponse('FORBIDDEN_NOT_MEMBER', 'لست عضواً نشطاً في هذه الشعبة.', 403);
    }
    if (subjectId && live.role === Role.TEACHER) {
      const scope = await authorizeTeacherForSubject(user, groupId, subjectId, env.DB, {
        allowAdminOverride: false,
      });
      if (!scope.authorized && scope.response) {
        return scope.response;
      }
    }
  }

  const snapshotJson = typeof body.snapshotJson === 'string' && body.snapshotJson.trim()
    ? body.snapshotJson
    : '{}';
  if (byteLength(snapshotJson) > MAX_SNAPSHOT_BYTES) {
    return errorResponse('PAYLOAD_TOO_LARGE', 'حجم بيانات السبورة يتجاوز الحد المسموح.', 413);
  }
  try {
    JSON.parse(snapshotJson);
  } catch {
    return errorResponse('INVALID_SNAPSHOT', 'تنسيق بيانات السبورة غير صالح.', 400);
  }

  const pageCount = Math.max(1, Math.min(200, Math.floor(Number(body.pageCount || 1))));
  const now = Date.now();
  const id = generateId('tb');

  await env.DB.prepare(
    `INSERT INTO tanboard_boards (id, owner_id, group_id, subject_id, title, snapshot_json, page_count, version, is_archived, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 1, 0, ?, ?)`
  ).bind(id, user.userId, groupId, subjectId, title, snapshotJson, pageCount, now, now).run();

  const row = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? LIMIT 1`).bind(id).first<BoardRow>();
  return jsonResponse({ board: row ? mapBoard(row, true) : null }, 201);
}

export async function handleGetTanBoard(boardId: string, user: UserContext, env: Env): Promise<Response> {
  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? AND is_archived = 0 LIMIT 1`)
    .bind(boardId).first<BoardRow>();
  if (!board) {
    return errorResponse('BOARD_NOT_FOUND', 'السبورة المطلوبة غير موجودة.', 404);
  }
  const allowed = await canReadBoard(user, board, env.DB);
  if (!allowed) {
    return errorResponse('FORBIDDEN', 'لا تملك صلاحية الوصول إلى هذه السبورة.', 403);
  }
  const activeSession = await env.DB.prepare(
    `SELECT * FROM tanboard_share_sessions WHERE board_id = ? AND status = 'ACTIVE' ORDER BY updated_at DESC LIMIT 1`
  ).bind(board.id).first<SessionRow>();

  return jsonResponse({
    board: mapBoard(board, true),
    activeSession: activeSession ? mapSession(activeSession) : null,
  });
}

export async function handleUpdateTanBoard(
  boardId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? AND is_archived = 0 LIMIT 1`)
    .bind(boardId).first<BoardRow>();
  if (!board) {
    return errorResponse('BOARD_NOT_FOUND', 'السبورة المطلوبة غير موجودة.', 404);
  }
  const writeCheck = await canWriteBoard(user, board, env.DB);
  if (!writeCheck.ok && writeCheck.error) return writeCheck.error;

  const body = await parseJsonBody<{
    title?: string;
    snapshotJson?: string;
    pageCount?: number;
    expectedVersion?: number;
  }>(request);
  if (!body) {
    return errorResponse('INVALID_JSON', 'بيانات الطلب غير صالحة.', 400);
  }

  if (typeof body.expectedVersion === 'number' && body.expectedVersion !== Number(board.version)) {
    return jsonResponse(
      {
        error: {
          code: 'VERSION_CONFLICT',
          message: 'تم تحديث السبورة من جهاز آخر. يرجى تحميل أحدث نسخة ثم المحاولة مجدداً.',
        },
        board: mapBoard(board, true),
      },
      409
    );
  }

  const nextTitle = body.title !== undefined ? normalizeTitle(body.title) : board.title;
  if (!nextTitle) {
    return errorResponse('INVALID_TITLE', 'عنوان السبورة لا يمكن أن يكون فارغاً.', 400);
  }

  let nextSnapshot = board.snapshot_json;
  if (body.snapshotJson !== undefined) {
    if (typeof body.snapshotJson !== 'string' || byteLength(body.snapshotJson) > MAX_SNAPSHOT_BYTES) {
      return errorResponse('PAYLOAD_TOO_LARGE', 'حجم بيانات السبورة يتجاوز الحد المسموح.', 413);
    }
    try {
      JSON.parse(body.snapshotJson);
    } catch {
      return errorResponse('INVALID_SNAPSHOT', 'تنسيق بيانات السبورة غير صالح.', 400);
    }
    nextSnapshot = body.snapshotJson;
  }

  const nextPageCount = body.pageCount !== undefined
    ? Math.max(1, Math.min(200, Math.floor(Number(body.pageCount))))
    : board.page_count;

  const now = Date.now();
  const currentVersion = Number(board.version);
  const updateResult = await env.DB.prepare(
    `UPDATE tanboard_boards
     SET title = ?, snapshot_json = ?, page_count = ?, version = version + 1, updated_at = ?
     WHERE id = ? AND version = ?`
  ).bind(nextTitle, nextSnapshot, nextPageCount, now, boardId, currentVersion).run();

  if (!updateResult.meta || (updateResult.meta.changes ?? 0) === 0) {
    const latest = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? LIMIT 1`)
      .bind(boardId).first<BoardRow>();
    return jsonResponse(
      {
        error: {
          code: 'VERSION_CONFLICT',
          message: 'حدث تعارض أثناء الحفظ المتزامن. أعد المزامنة.',
        },
        board: latest ? mapBoard(latest, true) : null,
      },
      409
    );
  }

  const updated = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? LIMIT 1`)
    .bind(boardId).first<BoardRow>();
  return jsonResponse({ board: updated ? mapBoard(updated, true) : null });
}

export async function handleDeleteTanBoard(boardId: string, user: UserContext, env: Env): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? AND is_archived = 0 LIMIT 1`)
    .bind(boardId).first<BoardRow>();
  if (!board) {
    return errorResponse('BOARD_NOT_FOUND', 'السبورة المطلوبة غير موجودة.', 404);
  }
  if (board.owner_id !== user.userId && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN', 'حذف السبورة مقتصر على مالكها أو الإدارة.', 403);
  }
  const now = Date.now();
  await env.DB.prepare(
    `UPDATE tanboard_share_sessions SET status = 'CLOSED', closed_at = ?, updated_at = ?
     WHERE board_id = ? AND status = 'ACTIVE'`
  ).bind(now, now, boardId).run();
  await env.DB.prepare(
    `UPDATE tanboard_boards SET is_archived = 1, updated_at = ? WHERE id = ?`
  ).bind(now, boardId).run();
  return jsonResponse({ deleted: true, boardId });
}

export async function handleCreateShareSession(
  boardId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? AND is_archived = 0 LIMIT 1`)
    .bind(boardId).first<BoardRow>();
  if (!board) {
    return errorResponse('BOARD_NOT_FOUND', 'السبورة المطلوبة غير موجودة.', 404);
  }

  const body = await parseJsonBody<{
    groupId?: string;
    subjectId?: string;
    mode?: string;
    externalRoomCode?: string;
    externalShareUrl?: string;
    ttlMinutes?: number;
  }>(request);
  if (!body) {
    return errorResponse('INVALID_JSON', 'بيانات الطلب غير صالحة.', 400);
  }

  const groupId = (body.groupId || board.group_id || '').trim();
  const subjectId = canonicalSubjectId((body.subjectId || board.subject_id || '').trim());

  if (!groupId || !subjectId) {
    return errorResponse('MISSING_SCOPE', 'يجب تحديد الشعبة والمادة قبل مشاركة السبورة.', 400);
  }

  // Validate optional external room metadata captured from the official spahboard-meeting service.
  let externalRoomCode: string | null = null;
  let externalShareUrl: string | null = null;
  if (body.externalRoomCode || body.externalShareUrl) {
    const ext = extractAndValidateExternalRoom(body.externalRoomCode, body.externalShareUrl);
    if (!ext.ok) {
      return errorResponse(ext.code, ext.message, 400);
    }
    externalRoomCode = ext.value.roomCode;
    externalShareUrl = ext.value.shareUrl;
  }

  // External Spahboard rooms own their sharing modes; Tanweer stores mode = NULL instead of guessing/defaulting.
  let mode: TanBoardShareMode | null = null;
  if (!externalRoomCode) {
    const rawMode = typeof body.mode === 'string' ? body.mode.trim().toUpperCase() : '';
    if (!rawMode) {
      return errorResponse('INVALID_MODE', 'وضع المشاركة مطلوب للجلسات الداخلية القديمة فقط.', 400);
    }
    if (!VALID_SHARE_MODES.has(rawMode as TanBoardShareMode)) {
      return errorResponse('INVALID_MODE', 'وضع المشاركة غير صالح.', 400);
    }
    mode = rawMode as TanBoardShareMode;
  }

  // Only an actively assigned teacher for this group+subject (or admin override) may start a lesson share session.
  const scope = await authorizeTeacherForSubject(user, groupId, subjectId, env.DB, {
    allowAdminOverride: true,
    auditAction: 'TANBOARD_SHARE_CREATE',
    targetId: boardId,
  });
  if (!scope.authorized && scope.response) {
    return scope.response;
  }

  if (board.owner_id !== user.userId && !scope.isAdminOverride) {
    return errorResponse('FORBIDDEN_NOT_OWNER', 'يمكن لمالك السبورة فقط مشاركتها مع الشعبة.', 403);
  }

  const now = Date.now();
  await expireStaleTanBoardSessions(env.DB, now);

  // Prevent duplicate registration / room hijacking for active external rooms.
  if (externalRoomCode) {
    const dup = await env.DB.prepare(
      `SELECT * FROM tanboard_share_sessions
       WHERE external_provider = ? AND external_room_code = ? AND status = 'ACTIVE' LIMIT 1`
    ).bind(OFFICIAL_SHARE_PROVIDER, externalRoomCode).first<SessionRow>();
    if (dup) {
      if (dup.host_user_id === user.userId && dup.board_id === boardId && dup.group_id === groupId) {
        return jsonResponse({
          session: mapSession(dup, true),
          deduplicated: true,
          capabilities: getGatewayCapabilities(),
        });
      }
      return errorResponse('EXTERNAL_ROOM_CONFLICT', 'رمز الغرفة الخارجية مرتبط بجلسة نشطة أخرى.', 409);
    }
  }

  // Close any previous active session for this same board so there is one authoritative live room.
  await env.DB.prepare(
    `UPDATE tanboard_share_sessions SET status = 'CLOSED', closed_at = ?, updated_at = ?
     WHERE board_id = ? AND status = 'ACTIVE'`
  ).bind(now, now, boardId).run();

  const sessionId = generateId('tbs');
  const joinCode = generateJoinCode();
  const { teacherName, groupName } = await resolveServerSessionMetadata(user.userId, groupId, env.DB);
  const ttlMs = body.ttlMinutes
    ? Math.max(15, Math.min(720, Math.floor(Number(body.ttlMinutes)))) * 60 * 1000
    : DEFAULT_SESSION_TTL_MS;
  const expiresAt = now + ttlMs;

  await env.DB.prepare(
    `UPDATE tanboard_boards SET group_id = ?, subject_id = ?, updated_at = ? WHERE id = ?`
  ).bind(groupId, subjectId, now, boardId).run();

  await env.DB.prepare(
    `INSERT INTO tanboard_share_sessions (
       id, board_id, group_id, subject_id, host_user_id, teacher_name, group_name,
       mode, status, join_code, external_provider, external_room_code, external_share_url,
       last_seq, expires_at, created_at, closed_at, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?, 0, ?, ?, NULL, ?)`
  ).bind(
    sessionId,
    boardId,
    groupId,
    subjectId,
    user.userId,
    teacherName,
    groupName,
    mode,
    joinCode,
    OFFICIAL_SHARE_PROVIDER,
    externalRoomCode,
    externalShareUrl,
    expiresAt,
    now,
    now
  ).run();

  await env.DB.prepare(
    `INSERT OR REPLACE INTO tanboard_session_participants (session_id, user_id, role, permission, joined_at, last_seen_at, left_at)
     VALUES (?, ?, ?, 'EDIT', ?, ?, NULL)`
  ).bind(sessionId, user.userId, scope.actorRole, now, now).run();

  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  return jsonResponse({
    session: session ? mapSession(session, true) : null,
    deduplicated: false,
    capabilities: getGatewayCapabilities(),
  }, 201);
}

/**
 * Registers an externally created spahboard-meeting room (auto-captured by the Android bridge)
 * through Tanweer's authenticated gateway so authorized students can join in 1 tap.
 */
export async function handleRegisterGatewaySession(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const body = await parseJsonBody<{
    boardId?: string;
    groupId?: string;
    subjectId?: string;
    mode?: string;
    externalRoomCode?: string;
    externalShareUrl?: string;
    ttlMinutes?: number;
  }>(request);
  if (!body) {
    return errorResponse('INVALID_JSON', 'بيانات الطلب غير صالحة.', 400);
  }
  const boardId = (body.boardId || '').trim();
  if (!boardId) {
    return errorResponse('MISSING_BOARD_ID', 'معرّف السبورة مطلوب.', 400);
  }
  if (!body.externalRoomCode && !body.externalShareUrl) {
    return errorResponse('MISSING_EXTERNAL_ROOM', 'رمز غرفة المشاركة الخارجية أو رابطها مطلوب.', 400);
  }
  // Explicitly strip any client-supplied mode; Spahboard UI is the sole mode authority.
  const delegatedPayload = {
    boardId,
    groupId: body.groupId,
    subjectId: body.subjectId,
    externalRoomCode: body.externalRoomCode,
    externalShareUrl: body.externalShareUrl,
    ttlMinutes: body.ttlMinutes,
  };
  const delegated = new Request(request.url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(delegatedPayload),
  });
  return handleCreateShareSession(boardId, user, delegated, env);
}

/**
 * Lists all active non-expired rooms across groups the user actively belongs to.
 * Intentionally omits raw external room codes until the student performs an authorized join.
 */
export async function handleListActiveRoomsForStudent(
  user: UserContext,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  await expireStaleTanBoardSessions(env.DB, Date.now());

  // List strictly registered external Spahboard gateway rooms (never surface legacy internal sessions here).
  const rows = await env.DB.prepare(
    `SELECT s.id, s.board_id, b.title AS board_title, s.group_id, s.group_name,
            s.subject_id, s.host_user_id, s.teacher_name, s.status,
            s.external_provider, s.expires_at, s.updated_at,
            CASE WHEN s.external_room_code IS NOT NULL AND s.external_share_url IS NOT NULL THEN 1 ELSE 0 END AS has_external_room
     FROM tanboard_share_sessions s
     JOIN tanboard_boards b ON b.id = s.board_id
     JOIN group_members gm ON gm.group_id = s.group_id AND gm.user_id = ? AND gm.status = 'ACTIVE'
     WHERE s.status = 'ACTIVE' AND b.is_archived = 0 AND s.external_room_code IS NOT NULL
     ORDER BY s.updated_at DESC
     LIMIT 50`
  ).bind(user.userId).all<{
    id: string;
    board_id: string;
    board_title: string;
    group_id: string;
    group_name: string | null;
    subject_id: string;
    host_user_id: string;
    teacher_name: string | null;
    status: TanBoardSessionStatus;
    external_provider: string | null;
    expires_at: number | null;
    updated_at: number;
    has_external_room: number;
  }>();

  return jsonResponse({
    rooms: (rows.results || []).map(r => ({
      sessionId: r.id,
      boardId: r.board_id,
      boardTitle: r.board_title,
      groupId: r.group_id,
      groupName: r.group_name || '',
      subjectId: r.subject_id,
      hostUserId: r.host_user_id,
      teacherName: r.teacher_name || '',
      mode: null,
      status: r.status,
      externalProvider: r.external_provider || OFFICIAL_SHARE_PROVIDER,
      hasExternalRoom: Number(r.has_external_room || 0) === 1,
      joinWithoutCode: true,
      expiresAt: r.expires_at ?? null,
      updatedAt: Number(r.updated_at),
    })),
    capabilities: getGatewayCapabilities(),
  });
}

export async function handleListGroupShareSessions(
  groupId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const member = await isActiveGroupMember(user.userId, groupId, env.DB);
  if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'لست عضواً نشطاً في هذه الشعبة.', 403);
  }

  const rows = await env.DB.prepare(
    `SELECT s.*, b.title AS board_title, b.page_count AS board_page_count, b.version AS board_version
     FROM tanboard_share_sessions s
     JOIN tanboard_boards b ON b.id = s.board_id
     WHERE s.group_id = ? AND s.status = 'ACTIVE' AND b.is_archived = 0
     ORDER BY s.updated_at DESC`
  ).bind(groupId).all<SessionRow & { board_title: string; board_page_count: number; board_version: number }>();

  return jsonResponse({
    sessions: (rows.results || []).map(row => ({
      ...mapSession(row),
      boardTitle: row.board_title,
      boardPageCount: Number(row.board_page_count || 1),
      boardVersion: Number(row.board_version || 1),
    })),
  });
}

export async function handleGetShareSession(
  sessionId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  const member = await isActiveGroupMember(user.userId, session.group_id, env.DB);
  if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'لست عضواً نشطاً في شعبة هذه الجلسة.', 403);
  }

  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? LIMIT 1`)
    .bind(session.board_id).first<BoardRow>();
  const participants = await env.DB.prepare(
    `SELECT p.user_id, p.role, p.permission, p.joined_at, p.last_seen_at, COALESCE(u.full_name, p.user_id) AS full_name
     FROM tanboard_session_participants p
     LEFT JOIN users u ON u.id = p.user_id
     WHERE p.session_id = ? AND p.left_at IS NULL
     ORDER BY p.joined_at ASC`
  ).bind(sessionId).all<{
    user_id: string;
    role: string;
    permission: 'VIEW' | 'EDIT';
    joined_at: number;
    last_seen_at: number;
    full_name: string;
  }>();

  const mappedParticipants = (participants.results || []).map(p => ({
    userId: p.user_id,
    fullName: p.full_name,
    role: p.role,
    permission: p.permission,
    joinedAt: Number(p.joined_at),
    lastSeenAt: Number(p.last_seen_at),
  }));

  // Exclude the host's own auto-inserted participant record so registrationCount
  // reflects recorded student join requests only (and is NOT live Spahboard presence).
  const studentJoinRequests = mappedParticipants.filter(p => p.userId !== session.host_user_id);

  return jsonResponse({
    session: mapSession(session),
    board: board ? mapBoard(board, true) : null,
    participants: mappedParticipants,
    registrationCount: studentJoinRequests.length,
  });
}

export async function handleJoinShareSession(
  sessionId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const now = Date.now();
  await expireStaleTanBoardSessions(env.DB, now);

  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  if (session.status !== 'ACTIVE') {
    return errorResponse('SESSION_CLOSED', 'تم إنهاء جلسة المشاركة هذه أو انتهت صلاحيتها.', 409);
  }

  const member = await isActiveGroupMember(user.userId, session.group_id, env.DB);
  if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'يجب أن تكون عضواً نشطاً في هذه الشعبة للانضمام.', 403);
  }

  const isExternalRoom = Boolean(session.external_room_code);
  const isHost = session.host_user_id === user.userId || live.role === Role.ADMIN || live.role === Role.SYSTEM_OWNER;
  // For external Spahboard rooms, Tanweer does not derive or enforce drawing permissions from `mode`.
  // The DB column retains a least-privilege marker ('VIEW' for non-hosts) strictly for legacy schema compatibility.
  const dbPermission: 'VIEW' | 'EDIT' = isExternalRoom
    ? (isHost ? 'EDIT' : 'VIEW')
    : ((isHost || session.mode !== 'VIEW_ONLY') ? 'EDIT' : 'VIEW');

  await env.DB.prepare(
    `INSERT OR REPLACE INTO tanboard_session_participants (session_id, user_id, role, permission, joined_at, last_seen_at, left_at)
     VALUES (?, ?, ?, ?, ?, ?, NULL)`
  ).bind(sessionId, user.userId, live.role, dbPermission, now, now).run();

  const board = await env.DB.prepare(`SELECT * FROM tanboard_boards WHERE id = ? LIMIT 1`)
    .bind(session.board_id).first<BoardRow>();

  return jsonResponse({
    session: mapSession(session, true),
    permission: isExternalRoom ? null : dbPermission,
    externalManagedModes: isExternalRoom,
    board: board ? mapBoard(board, true) : null,
    capabilities: getGatewayCapabilities(),
  });
}

export async function handleUpdateShareSessionMode(
  sessionId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  if (session.external_room_code) {
    return errorResponse(
      'EXTERNAL_MODE_MANAGED_BY_PROVIDER',
      'أوضاع المشاركة في الغرف الخارجية تُدار حصراً داخل واجهة Spahboard الرسمية.',
      409
    );
  }
  if (session.status !== 'ACTIVE') {
    return errorResponse('SESSION_CLOSED', 'جلسة المشاركة مغلقة بالفعل.', 409);
  }
  if (!(await canHostManageSession(user, session, env.DB))) {
    return errorResponse('FORBIDDEN', 'تغيير وضع المشاركة مقتصر على المعلم المضيف أو الإدارة.', 403);
  }

  const body = await parseJsonBody<{ mode?: string }>(request);
  const mode = (body?.mode || '').trim().toUpperCase() as TanBoardShareMode;
  if (!VALID_SHARE_MODES.has(mode)) {
    return errorResponse('INVALID_MODE', 'وضع المشاركة غير صالح.', 400);
  }

  const now = Date.now();
  await env.DB.prepare(
    `UPDATE tanboard_share_sessions SET mode = ?, updated_at = ? WHERE id = ?`
  ).bind(mode, now, sessionId).run();

  const nonHostPerm: 'VIEW' | 'EDIT' = mode === 'VIEW_ONLY' ? 'VIEW' : 'EDIT';
  await env.DB.prepare(
    `UPDATE tanboard_session_participants SET permission = ? WHERE session_id = ? AND user_id != ?`
  ).bind(nonHostPerm, sessionId, session.host_user_id).run();

  const updated = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  return jsonResponse({ session: updated ? mapSession(updated) : null });
}

export async function handleCloseShareSession(
  sessionId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  if (!(await canHostManageSession(user, session, env.DB))) {
    return errorResponse('FORBIDDEN', 'إنهاء جلسة المشاركة مقتصر على المعلم المضيف أو الإدارة.', 403);
  }

  const now = Date.now();
  // Closing a share session NEVER deletes the underlying board!
  await env.DB.prepare(
    `UPDATE tanboard_share_sessions SET status = 'CLOSED', closed_at = ?, updated_at = ? WHERE id = ?`
  ).bind(now, now, sessionId).run();

  const updated = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  return jsonResponse({ session: updated ? mapSession(updated) : null, boardPreserved: true });
}

export async function handlePostSessionOps(
  sessionId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  if (session.external_room_code) {
    return errorResponse(
      'EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER',
      'عمليات الرسم للغرف الخارجية تُدار حصراً داخل واجهة Spahboard الرسمية ولا يمكن إرسالها عبر مسار Tanweer القديم.',
      409
    );
  }
  if (session.status !== 'ACTIVE') {
    return errorResponse('SESSION_CLOSED', 'تم إنهاء جلسة المشاركة ولا يمكن إرسال تعديلات جديدة.', 409);
  }

  const member = await isActiveGroupMember(user.userId, session.group_id, env.DB);
  if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'لست عضواً نشطاً في هذه الشعبة.', 403);
  }

  const isHost = session.host_user_id === user.userId || live.role === Role.ADMIN || live.role === Role.SYSTEM_OWNER;
  if (!isHost && session.mode === 'VIEW_ONLY') {
    return errorResponse('FORBIDDEN_VIEW_ONLY', 'هذه الجلسة في وضع العرض فقط ولا يُسمح للطلاب بالتعديل.', 403);
  }

  const body = await parseJsonBody<{
    ops?: Array<{ clientOpId?: string; opType?: string; payloadJson?: string; baseVersion?: number }>;
  }>(request);
  if (!body || !Array.isArray(body.ops) || body.ops.length === 0) {
    return errorResponse('INVALID_OPS', 'لا توجد عمليات صالحة للإرسال.', 400);
  }
  if (body.ops.length > MAX_OPS_BATCH) {
    return errorResponse('TOO_MANY_OPS', 'عدد العمليات يتجاوز الحد الأقصى للدفعة الواحدة.', 400);
  }

  const accepted: Array<{ clientOpId: string; seq: number; deduplicated: boolean }> = [];
  const now = Date.now();

  for (const op of body.ops) {
    const clientOpId = typeof op.clientOpId === 'string' ? op.clientOpId.trim() : '';
    const opType = typeof op.opType === 'string' ? op.opType.trim().toUpperCase() : '';
    const payloadJson = typeof op.payloadJson === 'string' ? op.payloadJson : '{}';
    const baseVersion = Math.max(1, Math.floor(Number(op.baseVersion || 1)));

    if (!clientOpId || clientOpId.length > 100 || !opType || opType.length > 48) {
      return errorResponse('INVALID_OP', 'بنية العملية المرسلة غير صالحة.', 400);
    }
    if (byteLength(payloadJson) > MAX_OP_PAYLOAD_BYTES) {
      return errorResponse('PAYLOAD_TOO_LARGE', 'حجم العملية يتجاوز الحد المسموح.', 413);
    }
    try {
      JSON.parse(payloadJson);
    } catch {
      return errorResponse('INVALID_OP_PAYLOAD', 'بيانات العملية ليست JSON صالحاً.', 400);
    }

    // Idempotency: if this clientOpId was already recorded for this session, return existing seq.
    const existing = await env.DB.prepare(
      `SELECT seq FROM tanboard_ops WHERE session_id = ? AND client_op_id = ? LIMIT 1`
    ).bind(sessionId, clientOpId).first<{ seq: number }>();
    if (existing) {
      accepted.push({ clientOpId, seq: Number(existing.seq), deduplicated: true });
      continue;
    }

    // Strict conflict check in INTERACTIVE (turn-based/versioned) mode.
    const board = await env.DB.prepare(`SELECT version FROM tanboard_boards WHERE id = ? LIMIT 1`)
      .bind(session.board_id).first<{ version: number }>();
    const currentVersion = Number(board?.version || 1);
    if (session.mode === 'INTERACTIVE' && baseVersion !== currentVersion) {
      return jsonResponse(
        {
          error: {
            code: 'VERSION_CONFLICT',
            message: 'تغيّر إصدار السبورة قبل تطبيق تعديلك. حدّث السبورة ثم أعد المحاولة.',
          },
          currentVersion,
          accepted,
        },
        409
      );
    }

    // Monotonic sequence allocation with conditional update retry.
    let seq = 0;
    for (let attempt = 0; attempt < 5; attempt++) {
      const latestSession = await env.DB.prepare(
        `SELECT last_seq FROM tanboard_share_sessions WHERE id = ? LIMIT 1`
      ).bind(sessionId).first<{ last_seq: number }>();
      const prevSeq = Number(latestSession?.last_seq || 0);
      const nextSeq = prevSeq + 1;

      const bumped = await env.DB.prepare(
        `UPDATE tanboard_share_sessions SET last_seq = ?, updated_at = ? WHERE id = ? AND last_seq = ?`
      ).bind(nextSeq, now, sessionId, prevSeq).run();

      if (bumped.meta && (bumped.meta.changes ?? 0) > 0) {
        seq = nextSeq;
        break;
      }
    }
    if (seq === 0) {
      return errorResponse('SEQ_CONFLICT', 'تعذر تخصيص تسلسل العملية بسبب تزامن مرتفع. أعد المحاولة.', 409);
    }

    await env.DB.prepare(
      `INSERT INTO tanboard_ops (id, session_id, board_id, seq, client_op_id, author_id, op_type, payload_json, base_version, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      generateId('tbo'),
      sessionId,
      session.board_id,
      seq,
      clientOpId,
      user.userId,
      opType,
      payloadJson,
      baseVersion,
      now
    ).run();

    await env.DB.prepare(
      `UPDATE tanboard_boards SET version = version + 1, updated_at = ? WHERE id = ?`
    ).bind(now, session.board_id).run();

    accepted.push({ clientOpId, seq, deduplicated: false });
  }

  await env.DB.prepare(
    `UPDATE tanboard_session_participants SET last_seen_at = ? WHERE session_id = ? AND user_id = ?`
  ).bind(now, sessionId, user.userId).run();

  const finalBoard = await env.DB.prepare(`SELECT version FROM tanboard_boards WHERE id = ? LIMIT 1`)
    .bind(session.board_id).first<{ version: number }>();

  return jsonResponse({
    accepted,
    boardVersion: Number(finalBoard?.version || 1),
  });
}

export async function handleGetSessionOps(
  sessionId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const live = await isLiveActiveUser(user.userId, env.DB);
  if (!live.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  const session = await env.DB.prepare(`SELECT * FROM tanboard_share_sessions WHERE id = ? LIMIT 1`)
    .bind(sessionId).first<SessionRow>();
  if (!session) {
    return errorResponse('SESSION_NOT_FOUND', 'جلسة المشاركة غير موجودة.', 404);
  }
  if (session.external_room_code) {
    return errorResponse(
      'EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER',
      'عمليات الرسم للغرف الخارجية تُدار حصراً داخل واجهة Spahboard الرسمية ولا يمكن قراءتها عبر مسار Tanweer القديم.',
      409
    );
  }
  const member = await isActiveGroupMember(user.userId, session.group_id, env.DB);
  if (!member && live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN_NOT_MEMBER', 'لست عضواً نشطاً في هذه الشعبة.', 403);
  }

  const url = new URL(request.url);
  const afterSeq = Math.max(0, Math.floor(Number(url.searchParams.get('afterSeq') || 0)));

  const rows = await env.DB.prepare(
    `SELECT id, seq, client_op_id, author_id, op_type, payload_json, base_version, created_at
     FROM tanboard_ops
     WHERE session_id = ? AND seq > ?
     ORDER BY seq ASC
     LIMIT 200`
  ).bind(sessionId, afterSeq).all<{
    id: string;
    seq: number;
    client_op_id: string;
    author_id: string;
    op_type: string;
    payload_json: string;
    base_version: number;
    created_at: number;
  }>();

  return jsonResponse({
    sessionId,
    status: session.status,
    mode: session.mode,
    lastSeq: Number(session.last_seq || 0),
    ops: (rows.results || []).map(r => ({
      id: r.id,
      seq: Number(r.seq),
      clientOpId: r.client_op_id,
      authorId: r.author_id,
      opType: r.op_type,
      payloadJson: r.payload_json,
      baseVersion: Number(r.base_version),
      createdAt: Number(r.created_at),
    })),
  });
}
