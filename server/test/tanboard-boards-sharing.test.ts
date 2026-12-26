import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  handleCloseShareSession,
  handleCreateShareSession,
  handleCreateTanBoard,
  handleDeleteTanBoard,
  handleGetSessionOps,
  handleGetShareSession,
  handleGetTanBoard,
  handleJoinShareSession,
  handleListActiveRoomsForStudent,
  handleListGroupShareSessions,
  handleListTanBoards,
  handlePostSessionOps,
  handleRegisterGatewaySession,
  handleUpdateShareSessionMode,
  handleUpdateTanBoard,
} from '../src/services/tanboard';

interface TestUser {
  id: string;
  role: string;
  status: string;
  full_name: string;
  phone_number: string;
}

class TanBoardTestDb {
  users: Record<string, TestUser> = {
    admin_1: { id: 'admin_1', role: 'ADMIN', status: 'ACTIVE', full_name: 'Admin', phone_number: '7700001' },
    teacher_math: { id: 'teacher_math', role: 'TEACHER', status: 'ACTIVE', full_name: 'Mr. Khalid', phone_number: '7700002' },
    teacher_other: { id: 'teacher_other', role: 'TEACHER', status: 'ACTIVE', full_name: 'Mr. Tariq', phone_number: '7700003' },
    stu_member: { id: 'stu_member', role: 'STUDENT', status: 'ACTIVE', full_name: 'Saeed', phone_number: '7700004' },
    stu_member_2: { id: 'stu_member_2', role: 'STUDENT', status: 'ACTIVE', full_name: 'Omar', phone_number: '7700005' },
    stu_outsider: { id: 'stu_outsider', role: 'STUDENT', status: 'ACTIVE', full_name: 'Outsider', phone_number: '7700006' },
  };
  groupMembers: Array<{ group_id: string; user_id: string; role: string; status: string }> = [
    { group_id: 'g_10a', user_id: 'teacher_math', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_member', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'g_10a', user_id: 'stu_member_2', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'g_10b', user_id: 'teacher_other', role: 'TEACHER', status: 'ACTIVE' },
    { group_id: 'g_10b', user_id: 'stu_outsider', role: 'STUDENT', status: 'ACTIVE' },
  ];
  groups: Record<string, { id: string; name: string }> = {
    g_10a: { id: 'g_10a', name: 'Grade 10 - A' },
    g_10b: { id: 'g_10b', name: 'Grade 10 - B' },
  };
  teacherAssignments: Array<{ id: string; teacher_id: string; group_id: string; subject_id: string }> = [
    { id: 'ta_1', teacher_id: 'teacher_math', group_id: 'g_10a', subject_id: 'math' },
    { id: 'ta_2', teacher_id: 'teacher_other', group_id: 'g_10b', subject_id: 'english' },
  ];
  boards: Array<any> = [];
  sessions: Array<any> = [];
  participants: Array<any> = [];
  ops: Array<any> = [];
  auditLogs: Array<any> = [];

  prepare(rawSql: string) {
    const sql = rawSql.replace(/\s+/g, ' ').trim();
    const self = this;
    const exec = {
      params: [] as any[],
      bind(...args: any[]) {
        exec.params = args;
        return exec;
      },
      async first<T = any>(): Promise<T | null> {
        const res = await exec.all<T>();
        return res.results[0] ?? null;
      },
      async all<T = any>(): Promise<{ results: T[] }> {
        const p = exec.params;
        if (sql.includes("SELECT full_name FROM users WHERE id = ?")) {
          const u = self.users[p[0]];
          return { results: u ? ([{ full_name: u.full_name }] as T[]) : [] };
        }
        if (sql.includes("SELECT name FROM groups WHERE id = ?")) {
          const g = self.groups[p[0]];
          return { results: g ? ([{ name: g.name }] as T[]) : [] };
        }
        if (sql.includes("FROM users WHERE id = ?")) {
          const u = self.users[p[0]];
          return { results: u ? ([{ role: u.role, status: u.status }] as T[]) : [] };
        }
        if (sql.includes("FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE'")) {
          const m = self.groupMembers.find(
            x => x.group_id === p[0] && x.user_id === p[1] && x.status === 'ACTIVE'
          );
          return { results: m ? ([{ ok: 1, role: m.role, status: m.status }] as T[]) : [] };
        }
        if (sql.includes('FROM teacher_assignments WHERE teacher_id = ? AND group_id = ?')) {
          const a = self.teacherAssignments.find(
            x => x.teacher_id === p[0] && x.group_id === p[1] && (x.subject_id === p[2] || x.subject_id.toLowerCase() === String(p[3]).toLowerCase())
          );
          return { results: a ? ([{ id: a.id }] as T[]) : [] };
        }
        if (sql.includes('FROM teacher_assignments ta JOIN group_members gm')) {
          const ok = self.teacherAssignments.some(
            ta => ta.teacher_id === p[0] && ta.group_id === p[1] &&
              self.groupMembers.some(gm => gm.group_id === ta.group_id && gm.user_id === ta.teacher_id && gm.status === 'ACTIVE')
          );
          return { results: ok ? ([{ ok: 1 }] as T[]) : [] };
        }
        if (sql.startsWith('SELECT * FROM tanboard_boards WHERE owner_id = ?')) {
          const groupFilter = sql.includes('AND group_id = ?') ? p[1] : null;
          const rows = self.boards
            .filter(b => b.owner_id === p[0] && b.is_archived === 0 && (!groupFilter || b.group_id === groupFilter))
            .sort((a, b) => b.updated_at - a.updated_at);
          return { results: rows as T[] };
        }
        if (sql.includes('FROM tanboard_share_sessions s JOIN tanboard_boards b ON b.id = s.board_id JOIN group_members gm')) {
          const userId = p[0];
          const groupFilter = sql.includes('AND s.group_id = ?') ? p[1] : null;
          const isActiveRoomsList = sql.includes('AS has_external_room');
          const rows = self.sessions
            .filter(s => s.status === 'ACTIVE' && (!groupFilter || s.group_id === groupFilter))
            .filter(s => self.groupMembers.some(gm => gm.group_id === s.group_id && gm.user_id === userId && gm.status === 'ACTIVE'))
            .map(s => {
              const b = self.boards.find(x => x.id === s.board_id && x.is_archived === 0);
              if (!b) return null;
              if (isActiveRoomsList) {
                return {
                  id: s.id,
                  board_id: s.board_id,
                  board_title: b.title,
                  group_id: s.group_id,
                  group_name: s.group_name,
                  subject_id: s.subject_id,
                  host_user_id: s.host_user_id,
                  teacher_name: s.teacher_name,
                  mode: s.mode,
                  status: s.status,
                  external_provider: s.external_provider,
                  expires_at: s.expires_at,
                  updated_at: s.updated_at,
                  has_external_room: s.external_room_code ? 1 : 0,
                };
              }
              return {
                ...b,
                session_id: s.id,
                share_mode: s.mode,
                share_join_code: s.join_code,
                share_host_id: s.host_user_id,
                share_teacher_name: s.teacher_name,
                share_group_name: s.group_name,
                share_status: s.status,
                share_external_provider: s.external_provider,
              };
            })
            .filter(Boolean);
          return { results: rows as T[] };
        }
        if (sql.startsWith("SELECT * FROM tanboard_share_sessions WHERE external_provider = ? AND external_room_code = ? AND status = 'ACTIVE'")) {
          const s = self.sessions.find(
            x => x.external_provider === p[0] && x.external_room_code === p[1] && x.status === 'ACTIVE'
          );
          return { results: s ? ([s] as T[]) : [] };
        }
        if (sql.startsWith('SELECT * FROM tanboard_boards WHERE id = ? AND is_archived = 0')) {
          const b = self.boards.find(x => x.id === p[0] && x.is_archived === 0);
          return { results: b ? ([b] as T[]) : [] };
        }
        if (sql.startsWith('SELECT * FROM tanboard_boards WHERE id = ?')) {
          const b = self.boards.find(x => x.id === p[0]);
          return { results: b ? ([b] as T[]) : [] };
        }
        if (sql.startsWith('SELECT version FROM tanboard_boards WHERE id = ?')) {
          const b = self.boards.find(x => x.id === p[0]);
          return { results: b ? ([{ version: b.version }] as T[]) : [] };
        }
        if (sql.startsWith("SELECT 1 AS ok FROM tanboard_share_sessions WHERE board_id = ? AND group_id = ? AND status = 'ACTIVE'")) {
          const s = self.sessions.find(x => x.board_id === p[0] && x.group_id === p[1] && x.status === 'ACTIVE');
          return { results: s ? ([{ ok: 1 }] as T[]) : [] };
        }
        if (sql.startsWith("SELECT mode FROM tanboard_share_sessions WHERE board_id = ? AND group_id = ? AND status = 'ACTIVE'")) {
          const s = self.sessions.filter(x => x.board_id === p[0] && x.group_id === p[1] && x.status === 'ACTIVE').sort((a, b) => b.updated_at - a.updated_at)[0];
          return { results: s ? ([{ mode: s.mode }] as T[]) : [] };
        }
        if (sql.startsWith("SELECT * FROM tanboard_share_sessions WHERE board_id = ? AND status = 'ACTIVE'")) {
          const s = self.sessions.filter(x => x.board_id === p[0] && x.status === 'ACTIVE').sort((a, b) => b.updated_at - a.updated_at)[0];
          return { results: s ? ([s] as T[]) : [] };
        }
        if (sql.startsWith('SELECT * FROM tanboard_share_sessions WHERE id = ?')) {
          const s = self.sessions.find(x => x.id === p[0]);
          return { results: s ? ([s] as T[]) : [] };
        }
        if (sql.startsWith('SELECT last_seq FROM tanboard_share_sessions WHERE id = ?')) {
          const s = self.sessions.find(x => x.id === p[0]);
          return { results: s ? ([{ last_seq: s.last_seq }] as T[]) : [] };
        }
        if (sql.includes('SELECT s.*, b.title AS board_title')) {
          const rows = self.sessions
            .filter(s => s.group_id === p[0] && s.status === 'ACTIVE')
            .map(s => {
              const b = self.boards.find(x => x.id === s.board_id && x.is_archived === 0);
              return b ? { ...s, board_title: b.title, board_page_count: b.page_count, board_version: b.version } : null;
            })
            .filter(Boolean);
          return { results: rows as T[] };
        }
        if (sql.includes('FROM tanboard_session_participants p')) {
          const rows = self.participants
            .filter(x => x.session_id === p[0] && x.left_at == null)
            .map(x => ({ ...x, full_name: self.users[x.user_id]?.full_name ?? x.user_id }));
          return { results: rows as T[] };
        }
        if (sql.startsWith('SELECT seq FROM tanboard_ops WHERE session_id = ? AND client_op_id = ?')) {
          const o = self.ops.find(x => x.session_id === p[0] && x.client_op_id === p[1]);
          return { results: o ? ([{ seq: o.seq }] as T[]) : [] };
        }
        if (sql.includes('FROM tanboard_ops WHERE session_id = ? AND seq > ?')) {
          const rows = self.ops
            .filter(x => x.session_id === p[0] && x.seq > p[1])
            .sort((a, b) => a.seq - b.seq);
          return { results: rows as T[] };
        }
        throw new Error(`Unhandled SELECT SQL in TanBoardTestDb: ${sql}`);
      },
      async run() {
        const p = exec.params;
        if (sql.startsWith('INSERT INTO role_audit_log')) {
          self.auditLogs.push({ id: p[0], action: p[1], actor_id: p[2], details: p[5] });
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('INSERT INTO tanboard_boards')) {
          self.boards.push({
            id: p[0], owner_id: p[1], group_id: p[2], subject_id: p[3],
            title: p[4], snapshot_json: p[5], page_count: p[6], version: 1,
            is_archived: 0, created_at: p[7], updated_at: p[8],
          });
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_boards SET title = ?, snapshot_json = ?, page_count = ?, version = version + 1')) {
          const b = self.boards.find(x => x.id === p[4] && x.version === p[5]);
          if (!b) return { success: true, meta: { changes: 0 } };
          b.title = p[0]; b.snapshot_json = p[1]; b.page_count = p[2]; b.version += 1; b.updated_at = p[3];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_boards SET is_archived = 1')) {
          const b = self.boards.find(x => x.id === p[1]);
          if (!b) return { success: true, meta: { changes: 0 } };
          b.is_archived = 1; b.updated_at = p[0];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_boards SET group_id = ?, subject_id = ?')) {
          const b = self.boards.find(x => x.id === p[3]);
          if (!b) return { success: true, meta: { changes: 0 } };
          b.group_id = p[0]; b.subject_id = p[1]; b.updated_at = p[2];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_boards SET version = version + 1')) {
          const b = self.boards.find(x => x.id === p[1]);
          if (!b) return { success: true, meta: { changes: 0 } };
          b.version += 1; b.updated_at = p[0];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith("UPDATE tanboard_share_sessions SET status = 'EXPIRED'")) {
          let changes = 0;
          for (const s of self.sessions) {
            if (s.status === 'ACTIVE' && s.expires_at != null && s.expires_at <= p[2]) {
              s.status = 'EXPIRED';
              s.closed_at = s.closed_at ?? p[0];
              s.updated_at = p[1];
              changes++;
            }
          }
          return { success: true, meta: { changes } };
        }
        if (sql.startsWith("UPDATE tanboard_share_sessions SET status = 'CLOSED', closed_at = ?, updated_at = ? WHERE board_id = ?")) {
          let changes = 0;
          for (const s of self.sessions) {
            if (s.board_id === p[2] && s.status === 'ACTIVE') {
              s.status = 'CLOSED'; s.closed_at = p[0]; s.updated_at = p[1]; changes++;
            }
          }
          return { success: true, meta: { changes } };
        }
        if (sql.startsWith("UPDATE tanboard_share_sessions SET status = 'CLOSED', closed_at = ?, updated_at = ? WHERE id = ?")) {
          const s = self.sessions.find(x => x.id === p[2]);
          if (!s) return { success: true, meta: { changes: 0 } };
          s.status = 'CLOSED'; s.closed_at = p[0]; s.updated_at = p[1];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('INSERT INTO tanboard_share_sessions')) {
          self.sessions.push({
            id: p[0], board_id: p[1], group_id: p[2], subject_id: p[3],
            host_user_id: p[4], teacher_name: p[5], group_name: p[6],
            mode: p[7], status: 'ACTIVE', join_code: p[8],
            external_provider: p[9], external_room_code: p[10], external_share_url: p[11],
            last_seq: 0, expires_at: p[12], created_at: p[13], closed_at: null, updated_at: p[14],
          });
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_share_sessions SET mode = ?, updated_at = ? WHERE id = ?')) {
          const s = self.sessions.find(x => x.id === p[2]);
          if (!s) return { success: true, meta: { changes: 0 } };
          s.mode = p[0]; s.updated_at = p[1];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_share_sessions SET last_seq = ?, updated_at = ? WHERE id = ? AND last_seq = ?')) {
          const s = self.sessions.find(x => x.id === p[2] && x.last_seq === p[3]);
          if (!s) return { success: true, meta: { changes: 0 } };
          s.last_seq = p[0]; s.updated_at = p[1];
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('INSERT OR REPLACE INTO tanboard_session_participants')) {
          const isHostEdit = sql.includes("'EDIT'");
          const sessionId = p[0];
          const userId = p[1];
          const role = p[2];
          const perm = isHostEdit ? 'EDIT' : p[3];
          const joinedAt = isHostEdit ? p[3] : p[4];
          const seenAt = isHostEdit ? p[4] : p[5];
          const idx = self.participants.findIndex(x => x.session_id === sessionId && x.user_id === userId);
          const row = { session_id: sessionId, user_id: userId, role, permission: perm, joined_at: joinedAt, last_seen_at: seenAt, left_at: null };
          if (idx >= 0) self.participants[idx] = row; else self.participants.push(row);
          return { success: true, meta: { changes: 1 } };
        }
        if (sql.startsWith('UPDATE tanboard_session_participants SET permission = ?')) {
          let changes = 0;
          for (const part of self.participants) {
            if (part.session_id === p[1] && part.user_id !== p[2]) { part.permission = p[0]; changes++; }
          }
          return { success: true, meta: { changes } };
        }
        if (sql.startsWith('UPDATE tanboard_session_participants SET last_seen_at = ?')) {
          const part = self.participants.find(x => x.session_id === p[1] && x.user_id === p[2]);
          if (part) part.last_seen_at = p[0];
          return { success: true, meta: { changes: part ? 1 : 0 } };
        }
        if (sql.startsWith('INSERT INTO tanboard_ops')) {
          self.ops.push({
            id: p[0], session_id: p[1], board_id: p[2], seq: p[3],
            client_op_id: p[4], author_id: p[5], op_type: p[6],
            payload_json: p[7], base_version: p[8], created_at: p[9],
          });
          return { success: true, meta: { changes: 1 } };
        }
        throw new Error(`Unhandled RUN SQL in TanBoardTestDb: ${sql}`);
      },
    };
    return exec;
  }
}

function makeEnv(db: TanBoardTestDb): Env {
  return { DB: db as unknown as D1Database } as Env;
}

function makeUser(userId: string, role: string, groupId = 'g_10a'): UserContext {
  return {
    userId,
    phoneNumber: '7700000',
    fullName: userId,
    gradeId: 10,
    sectionId: 'a',
    role,
    deviceId: 'dev_1',
    defaultGroupId: groupId,
  };
}

function jsonReq(method: string, url: string, body?: unknown): Request {
  return new Request(url, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
}

describe('TanBoard boards, permissions, sharing & conflict handling', () => {
  it('enforces board ownership, updates with optimistic concurrency, and rejects stale writes', async () => {
    const db = new TanBoardTestDb();
    const env = makeEnv(db);
    const teacher = makeUser('teacher_math', 'TEACHER');
    const student = makeUser('stu_member', 'STUDENT');

    const createRes = await handleCreateTanBoard(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', {
        title: 'Lesson 1 Fractions',
        groupId: 'g_10a',
        subjectId: 'math',
        snapshotJson: JSON.stringify({ pages: [{ id: 'p1', strokes: [] }] }),
        pageCount: 1,
      }),
      env
    );
    expect(createRes.status).toBe(201);
    const created = await createRes.json() as any;
    const boardId = created.board.id;
    expect(created.board.version).toBe(1);

    // Unshared board is private from students
    const stuRead = await handleGetTanBoard(boardId, student, env);
    expect(stuRead.status).toBe(403);

    // Valid version update bumps version -> 2
    const upd1 = await handleUpdateTanBoard(
      boardId,
      teacher,
      jsonReq('PATCH', `https://t/api/v1/tanboard/boards/${boardId}`, {
        title: 'Lesson 1 Fractions Updated',
        expectedVersion: 1,
      }),
      env
    );
    expect(upd1.status).toBe(200);
    expect(((await upd1.json()) as any).board.version).toBe(2);

    // Stale expectedVersion returns 409 conflict with latest board snapshot
    const conflict = await handleUpdateTanBoard(
      boardId,
      teacher,
      jsonReq('PATCH', `https://t/api/v1/tanboard/boards/${boardId}`, {
        title: 'Stale Overwrite',
        expectedVersion: 1,
      }),
      env
    );
    expect(conflict.status).toBe(409);
    const conflictBody = await conflict.json() as any;
    expect(conflictBody.error.code).toBe('VERSION_CONFLICT');
    expect(conflictBody.board.version).toBe(2);
  });

  it('rejects unassigned teachers and students from creating classroom share sessions', async () => {
    const db = new TanBoardTestDb();
    const env = makeEnv(db);
    const teacher = makeUser('teacher_math', 'TEACHER');
    const otherTeacher = makeUser('teacher_other', 'TEACHER', 'g_10b');
    const student = makeUser('stu_member', 'STUDENT');

    const boardRes = await handleCreateTanBoard(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', { title: 'Algebra Board', groupId: 'g_10a', subjectId: 'math' }),
      env
    );
    const boardId = ((await boardRes.json()) as any).board.id;

    // Unassigned teacher cannot share in g_10a/math
    const otherRes = await handleCreateShareSession(
      boardId,
      otherTeacher,
      jsonReq('POST', `https://t/api/v1/tanboard/boards/${boardId}/share`, {
        groupId: 'g_10a',
        subjectId: 'math',
        mode: 'VIEW_ONLY',
      }),
      env
    );
    expect(otherRes.status).toBe(403);

    // Student cannot start a share session
    const stuRes = await handleCreateShareSession(
      boardId,
      student,
      jsonReq('POST', `https://t/api/v1/tanboard/boards/${boardId}/share`, {
        groupId: 'g_10a',
        subjectId: 'math',
        mode: 'VIEW_ONLY',
      }),
      env
    );
    expect(stuRes.status).toBe(403);
  });

  it('enforces VIEW_ONLY, INTERACTIVE conflicts, COLLABORATIVE idempotent ordering, and session close preservation', async () => {
    const db = new TanBoardTestDb();
    const env = makeEnv(db);
    const teacher = makeUser('teacher_math', 'TEACHER');
    const stu = makeUser('stu_member', 'STUDENT');
    const outsider = makeUser('stu_outsider', 'STUDENT', 'g_10b');

    const boardRes = await handleCreateTanBoard(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', {
        title: 'Geometry Live',
        groupId: 'g_10a',
        subjectId: 'math',
      }),
      env
    );
    const boardId = ((await boardRes.json()) as any).board.id;

    // Teacher starts VIEW_ONLY session
    const shareRes = await handleCreateShareSession(
      boardId,
      teacher,
      jsonReq('POST', `https://t/api/v1/tanboard/boards/${boardId}/share`, {
        groupId: 'g_10a',
        subjectId: 'math',
        mode: 'VIEW_ONLY',
      }),
      env
    );
    expect(shareRes.status).toBe(201);
    const sessionId = ((await shareRes.json()) as any).session.id;

    // Outsider cannot list or join g_10a session
    expect((await handleListGroupShareSessions('g_10a', outsider, env)).status).toBe(403);
    expect((await handleJoinShareSession(sessionId, outsider, env)).status).toBe(403);

    // Group student joins with VIEW permission
    const joinRes = await handleJoinShareSession(sessionId, stu, env);
    expect(joinRes.status).toBe(200);
    expect(((await joinRes.json()) as any).permission).toBe('VIEW');

    // VIEW_ONLY rejects student edits
    const blockedOp = await handlePostSessionOps(
      sessionId,
      stu,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-view-1', opType: 'STROKE', payloadJson: '{"x":1}', baseVersion: 1 }],
      }),
      env
    );
    expect(blockedOp.status).toBe(403);

    // Switch to COLLABORATIVE -> student can submit idempotent ordered ops
    const modeRes = await handleUpdateShareSessionMode(
      sessionId,
      teacher,
      jsonReq('PATCH', `https://t/api/v1/tanboard/sessions/${sessionId}/mode`, { mode: 'COLLABORATIVE' }),
      env
    );
    expect(modeRes.status).toBe(200);

    const opRes1 = await handlePostSessionOps(
      sessionId,
      stu,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [
          { clientOpId: 'op-1', opType: 'STROKE', payloadJson: '{"color":"#00E5FF"}', baseVersion: 1 },
          { clientOpId: 'op-1', opType: 'STROKE', payloadJson: '{"color":"#00E5FF"}', baseVersion: 1 },
        ],
      }),
      env
    );
    expect(opRes1.status).toBe(200);
    const body1 = await opRes1.json() as any;
    expect(body1.accepted).toHaveLength(2);
    expect(body1.accepted[0].seq).toBe(1);
    expect(body1.accepted[0].deduplicated).toBe(false);
    expect(body1.accepted[1].seq).toBe(1);
    expect(body1.accepted[1].deduplicated).toBe(true);

    // Switch to INTERACTIVE -> stale baseVersion triggers 409 conflict
    await handleUpdateShareSessionMode(
      sessionId,
      teacher,
      jsonReq('PATCH', `https://t/api/v1/tanboard/sessions/${sessionId}/mode`, { mode: 'INTERACTIVE' }),
      env
    );
    const staleInteractive = await handlePostSessionOps(
      sessionId,
      stu,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-2', opType: 'STROKE', payloadJson: '{"x":2}', baseVersion: 1 }],
      }),
      env
    );
    expect(staleInteractive.status).toBe(409);

    // Incremental ops fetch returns ordered sequence
    const opsFetch = await handleGetSessionOps(
      sessionId,
      stu,
      new Request(`https://t/api/v1/tanboard/sessions/${sessionId}/ops?afterSeq=0`),
      env
    );
    expect(opsFetch.status).toBe(200);
    const opsData = await opsFetch.json() as any;
    expect(opsData.ops).toHaveLength(1);
    expect(opsData.ops[0].seq).toBe(1);

    // Closing session rejects new ops but preserves the board!
    const closeRes = await handleCloseShareSession(sessionId, teacher, env);
    expect(closeRes.status).toBe(200);
    expect(((await closeRes.json()) as any).boardPreserved).toBe(true);

    const postAfterClose = await handlePostSessionOps(
      sessionId,
      teacher,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-3', opType: 'STROKE', payloadJson: '{}', baseVersion: 2 }],
      }),
      env
    );
    expect(postAfterClose.status).toBe(409);

    // Owner still reads board after closing session
    const preserved = await handleGetTanBoard(boardId, teacher, env);
    expect(preserved.status).toBe(200);
    // Participant sees session status CLOSED
    const closedSessionInfo = await handleGetShareSession(sessionId, stu, env);
    expect(((await closedSessionInfo.json()) as any).session.status).toBe('CLOSED');

    // List boards returns owner board cleanly
    const listRes = await handleListTanBoards(teacher, new Request('https://t/api/v1/tanboard/boards'), env);
    expect(((await listRes.json()) as any).boards).toHaveLength(1);

    // Delete archives board (non-owner rejected)
    expect((await handleDeleteTanBoard(boardId, stu, env)).status).toBe(403);
    expect((await handleDeleteTanBoard(boardId, teacher, env)).status).toBe(200);
    expect((await handleGetTanBoard(boardId, teacher, env)).status).toBe(404);
  });

  it('registers external spahboard-meeting rooms via gateway, prevents hijack, and enables 1-tap student join without leaking raw codes', async () => {
    const db = new TanBoardTestDb();
    const env = makeEnv(db);
    const teacher = makeUser('teacher_math', 'TEACHER');
    const otherTeacher = makeUser('teacher_other', 'TEACHER', 'g_10b');
    const stu = makeUser('stu_member', 'STUDENT');
    const outsider = makeUser('stu_outsider', 'STUDENT', 'g_10b');

    const boardRes = await handleCreateTanBoard(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', {
        title: 'Physics Live Board',
        groupId: 'g_10a',
        subjectId: 'math',
      }),
      env
    );
    const boardId = ((await boardRes.json()) as any).board.id;

    // Reject untrusted external host
    const badHost = await handleRegisterGatewaySession(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/gateway/register', {
        boardId,
        groupId: 'g_10a',
        subjectId: 'math',
        externalShareUrl: 'https://evil.example.com/share.html?room=ABC123',
      }),
      env
    );
    expect(badHost.status).toBe(400);

    // Valid registration derives teacherName & groupName server-side
    const reg1 = await handleRegisterGatewaySession(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/gateway/register', {
        boardId,
        groupId: 'g_10a',
        subjectId: 'math',
        mode: 'COLLABORATIVE',
        externalRoomCode: 'room_live99',
        externalShareUrl: 'https://spahboard-meeting.ninjascribe.workers.dev/share?room=LIVE99',
      }),
      env
    );
    expect(reg1.status).toBe(201);
    const body1 = await reg1.json() as any;
    expect(body1.session.teacherName).toBe('Mr. Khalid');
    expect(body1.session.groupName).toBe('Grade 10 - A');
    expect(body1.session.externalRoomCode).toBe('LIVE99');
    expect(body1.session.externalShareUrl).toBe('https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=LIVE99');
    const sessionId = body1.session.id;

    // Host alone must report registrationCount = 0 (student join requests only, not host or live presence)
    const detailBeforeJoin = await handleGetShareSession(sessionId, teacher, env);
    expect(detailBeforeJoin.status).toBe(200);
    expect(((await detailBeforeJoin.json()) as any).registrationCount).toBe(0);

    // Duplicate registration by same host/board/group is deduplicated
    const regDup = await handleRegisterGatewaySession(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/gateway/register', {
        boardId,
        groupId: 'g_10a',
        subjectId: 'math',
        externalRoomCode: 'LIVE99',
      }),
      env
    );
    expect(regDup.status).toBe(200);
    expect(((await regDup.json()) as any).deduplicated).toBe(true);

    // Another teacher cannot hijack the same active external room code
    const otherBoardRes = await handleCreateTanBoard(
      otherTeacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', {
        title: 'Other Board',
        groupId: 'g_10b',
        subjectId: 'english',
      }),
      env
    );
    const otherBoardId = ((await otherBoardRes.json()) as any).board.id;
    const hijack = await handleRegisterGatewaySession(
      otherTeacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/gateway/register', {
        boardId: otherBoardId,
        groupId: 'g_10b',
        subjectId: 'english',
        externalRoomCode: 'LIVE99',
      }),
      env
    );
    expect(hijack.status).toBe(409);
    expect(((await hijack.json()) as any).error.code).toBe('EXTERNAL_ROOM_CONFLICT');

    // Authorized student sees room metadata WITHOUT raw external room code/URL
    const activeRes = await handleListActiveRoomsForStudent(stu, env);
    expect(activeRes.status).toBe(200);
    const activeData = await activeRes.json() as any;
    expect(activeData.rooms).toHaveLength(1);
    expect(activeData.rooms[0].boardTitle).toBe('Physics Live Board');
    expect(activeData.rooms[0].teacherName).toBe('Mr. Khalid');
    expect(activeData.rooms[0].hasExternalRoom).toBe(true);
    expect(activeData.rooms[0].externalRoomCode).toBeUndefined();
    expect(activeData.rooms[0].externalShareUrl).toBeUndefined();

    // Outsider sees no active rooms for g_10a
    const outsiderActive = await handleListActiveRoomsForStudent(outsider, env);
    expect(((await outsiderActive.json()) as any).rooms).toHaveLength(0);

    // Authorized 1-tap join releases the canonical externalShareUrl.
    // For external Spahboard rooms, API returns permission=null (Spahboard owns modes/drawing),
    // while DB participants table retains least-privilege 'VIEW' for legacy schema compatibility.
    const joinRes = await handleJoinShareSession(sessionId, stu, env);
    expect(joinRes.status).toBe(200);
    const joinData = await joinRes.json() as any;
    expect(joinData.session.externalShareUrl).toBe('https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=LIVE99');
    expect(joinData.permission).toBeNull();
    expect(joinData.externalManagedModes).toBe(true);

    // Confirm student is recorded with VIEW permission in participants table
    const stuParticipant = db.participants.find(p => p.session_id === sessionId && p.user_id === stu.userId);
    expect(stuParticipant?.permission).toBe('VIEW');

    // After 1 student joins, registrationCount becomes 1 (host still excluded)
    const detailAfterJoin = await handleGetShareSession(sessionId, teacher, env);
    expect(detailAfterJoin.status).toBe(200);
    expect(((await detailAfterJoin.json()) as any).registrationCount).toBe(1);

    // Legacy ops API (POST & GET) MUST be rejected on external Spahboard rooms
    const opsCountBefore = db.ops.length;
    const boardVersionBefore = db.boards.find(b => b.id === boardId)?.version;

    const extPostStu = await handlePostSessionOps(
      sessionId,
      stu,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-ext-stu-1', opType: 'STROKE', payloadJson: '{"x":1}', baseVersion: boardVersionBefore }],
      }),
      env
    );
    expect(extPostStu.status).toBe(409);
    expect(((await extPostStu.json()) as any).error.code).toBe('EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER');

    const extPostHost = await handlePostSessionOps(
      sessionId,
      teacher,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-ext-host-1', opType: 'STROKE', payloadJson: '{"x":2}', baseVersion: boardVersionBefore }],
      }),
      env
    );
    expect(extPostHost.status).toBe(409);
    expect(((await extPostHost.json()) as any).error.code).toBe('EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER');

    expect(db.ops.length).toBe(opsCountBefore);
    expect(db.boards.find(b => b.id === boardId)?.version).toBe(boardVersionBefore);

    const extGetStu = await handleGetSessionOps(
      sessionId,
      stu,
      new Request(`https://t/api/v1/tanboard/sessions/${sessionId}/ops?afterSeq=0`),
      env
    );
    expect(extGetStu.status).toBe(409);
    expect(((await extGetStu.json()) as any).error.code).toBe('EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER');

    const extGetHost = await handleGetSessionOps(
      sessionId,
      teacher,
      new Request(`https://t/api/v1/tanboard/sessions/${sessionId}/ops?afterSeq=0`),
      env
    );
    expect(extGetHost.status).toBe(409);
    expect(((await extGetHost.json()) as any).error.code).toBe('EXTERNAL_ROOM_OPS_MANAGED_BY_PROVIDER');

    // Outsider MUST receive 403 before 409 on external room mode & ops endpoints
    const extModeOutsider = await handleUpdateShareSessionMode(
      sessionId,
      outsider,
      jsonReq('PATCH', `https://t/api/v1/tanboard/sessions/${sessionId}/mode`, { mode: 'VIEW_ONLY' }),
      env
    );
    expect(extModeOutsider.status).toBe(403);
    expect(((await extModeOutsider.json()) as any).error.code).toBe('FORBIDDEN');

    const extPostOutsider = await handlePostSessionOps(
      sessionId,
      outsider,
      jsonReq('POST', `https://t/api/v1/tanboard/sessions/${sessionId}/ops`, {
        ops: [{ clientOpId: 'op-ext-out-1', opType: 'STROKE', payloadJson: '{"x":9}', baseVersion: boardVersionBefore }],
      }),
      env
    );
    expect(extPostOutsider.status).toBe(403);
    expect(((await extPostOutsider.json()) as any).error.code).toBe('FORBIDDEN_NOT_MEMBER');

    const extGetOutsider = await handleGetSessionOps(
      sessionId,
      outsider,
      new Request(`https://t/api/v1/tanboard/sessions/${sessionId}/ops?afterSeq=0`),
      env
    );
    expect(extGetOutsider.status).toBe(403);
    expect(((await extGetOutsider.json()) as any).error.code).toBe('FORBIDDEN_NOT_MEMBER');

    // Reject oversized snapshot > 512 KiB
    const oversized = JSON.stringify({ data: 'x'.repeat(512 * 1024 + 10) });
    const bigRes = await handleCreateTanBoard(
      teacher,
      jsonReq('POST', 'https://t/api/v1/tanboard/boards', {
        title: 'Too Big',
        snapshotJson: oversized,
      }),
      env
    );
    expect(bigRes.status).toBe(413);
  });
});
