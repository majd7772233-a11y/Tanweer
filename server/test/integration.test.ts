import { describe, it, expect, beforeEach } from 'vitest';
import app from '../src/index';
import { Env } from '../src/env';

// In-Memory mock D1 for full integration testing
class MockD1PreparedStatement {
  private db: MockD1Database;
  private sql: string;
  private params: any[];

  constructor(db: MockD1Database, sql: string, params: any[] = []) {
    this.db = db;
    this.sql = sql;
    this.params = params;
  }

  bind(...params: any[]) {
    return new MockD1PreparedStatement(this.db, this.sql, params);
  }

  async first<T = unknown>(): Promise<T | null> {
    const results = this.db.executeSql(this.sql, this.params);
    return (results[0] as T) || null;
  }

  async all<T = unknown>(): Promise<{ results: T[] }> {
    const results = this.db.executeSql(this.sql, this.params);
    return { results: results as T[] };
  }

  async run(): Promise<{ success: boolean; meta: { changes: number } }> {
    const changes = this.db.executeSql(this.sql, this.params);
    return { success: true, meta: { changes: changes.length } };
  }
}

class MockD1Database {
  public tables: Record<string, any[]> = {
    users: [],
    sessions: [],
    devices: [],
    groups: [],
    group_members: [],
    teacher_assignments: [],
    subjects: [],
    schedule_versions: [],
    schedule_slots: [],
    schedule_proposals: [],
    contents: [],
    homeworks: [],
    homework_completions: [],
    exams: [],
    events: [],
    issues: [],
    issue_comments: [],
    group_messages: [],
    user_dismissed_announcements: [],
    media_blobs: [],
    role_audit_log: [],
  };

  prepare(sql: string) {
    return new MockD1PreparedStatement(this, sql);
  }

  async batch(statements: MockD1PreparedStatement[]): Promise<Array<{ success: boolean; meta: { changes: number } }>> {
    const results = [];
    for (const statement of statements) {
      results.push(await statement.run());
    }
    return results;
  }

  executeSql(sql: string, params: any[]): any[] {
    const trimmed = sql.trim();
    const normalized = trimmed.replace(/\s+/g, ' ');

    // Guarded schedule-version creation used by the atomic first-slot setup path.
    if (
      /^INSERT INTO schedule_versions/i.test(normalized) &&
      normalized.includes('SELECT ?') &&
      normalized.includes('NOT EXISTS')
    ) {
      const [id, groupId, versionNumber, validFrom, createdAt, createdBy, guardGroupId] = params;
      const hasActive = (this.tables.schedule_versions || []).some(
        (row) => row.group_id === guardGroupId && row.is_active === 1
      );
      if (hasActive) return [];
      const row = {
        id, group_id: groupId, version_number: versionNumber,
        valid_from: validFrom, valid_until: null, is_active: 1,
        created_at: createdAt, created_by: createdBy,
      };
      this.tables.schedule_versions.push(row);
      return [row];
    }

    // Guarded schedule-slot creation. Check both active version and slot-position uniqueness.
    if (
      /^INSERT INTO schedule_slots/i.test(normalized) &&
      normalized.includes('SELECT ?') &&
      normalized.includes('NOT EXISTS')
    ) {
      const [
        id, versionId, dayOfWeek, slotOrder, subjectId, startTime, endTime,
        activeVersionId, groupId, positionVersionId, positionDay, positionOrder,
      ] = params;
      const activeVersion = (this.tables.schedule_versions || []).some(
        (row) => row.id === activeVersionId && row.group_id === groupId && row.is_active === 1
      );
      const occupied = (this.tables.schedule_slots || []).some(
        (row) => row.version_id === positionVersionId &&
          row.day_of_week === positionDay && row.slot_order === positionOrder
      );
      if (!activeVersion || occupied) return [];
      const row = {
        id, version_id: versionId, day_of_week: dayOfWeek, slot_order: slotOrder,
        subject_id: subjectId, start_time: startTime, end_time: endTime,
      };
      this.tables.schedule_slots.push(row);
      return [row];
    }

    // Device-session lifecycle: model the conditional D1 writes used by authentication.
    if (/^DELETE FROM sessions WHERE user_id = \? AND \(expires_at <= \? OR device_id = \?\)$/i.test(normalized)) {
      const [userId, now, deviceId] = params;
      const rows = this.tables.sessions || [];
      const removed = rows.filter(row =>
        row.user_id === userId && (Number(row.expires_at) <= Number(now) || row.device_id === deviceId)
      );
      this.tables.sessions = rows.filter(row => !removed.includes(row));
      return removed;
    }

    if (/^INSERT INTO sessions \(id, user_id, device_id, refresh_token_hash, expires_at, created_at\) SELECT/i.test(normalized)) {
      const [id, userId, deviceId, tokenHash, expiresAt, createdAt, countUserId, now, maxDevices] = params;
      const activeDeviceIds = new Set(
        (this.tables.sessions || [])
          .filter(row => row.user_id === countUserId && Number(row.expires_at) > Number(now))
          .map(row => row.device_id)
      );
      if (activeDeviceIds.size >= Number(maxDevices)) return [];
      const row = {
        id,
        user_id: userId,
        device_id: deviceId,
        refresh_token_hash: tokenHash,
        expires_at: expiresAt,
        created_at: createdAt,
      };
      this.tables.sessions.push(row);
      return [row];
    }

    if (/^INSERT INTO devices \(device_id, user_id, platform, app_version, push_token, last_seen\) SELECT/i.test(normalized)) {
      const [deviceId, userId, platform, appVersion, lastSeen, sessionId, expectedUserId, expectedTokenHash] = params;
      const session = (this.tables.sessions || []).find(row =>
        row.id === sessionId && row.user_id === expectedUserId && row.refresh_token_hash === expectedTokenHash
      );
      if (!session) return [];
      const existing = (this.tables.devices || []).find(row => row.device_id === deviceId);
      if (existing) {
        Object.assign(existing, { user_id: userId, platform, app_version: appVersion, last_seen: lastSeen });
        return [existing];
      }
      const row = {
        device_id: deviceId,
        user_id: userId,
        platform,
        app_version: appVersion,
        push_token: null,
        last_seen: lastSeen,
      };
      this.tables.devices.push(row);
      return [row];
    }

    // Schedule proposal INSERT has a literal PENDING status and vote counters,
    // so its bound created_at value is the ninth parameter, not the status column.
    if (/^INSERT INTO schedule_proposals/i.test(normalized)) {
      const [id, groupId, proposedBy, dayOfWeek, slotOrder, oldSubjectId, newSubjectId, reason, createdAt] = params;
      const row = {
        id,
        group_id: groupId,
        proposed_by: proposedBy,
        day_of_week: dayOfWeek,
        slot_order: slotOrder,
        old_subject_id: oldSubjectId,
        new_subject_id: newSubjectId,
        reason,
        status: 'PENDING',
        votes_for: 1,
        votes_against: 0,
        created_at: createdAt,
      };
      this.tables.schedule_proposals.push(row);
      return [row];
    }

    // INSERT INTO / INSERT OR IGNORE INTO
    // D1 reports zero changes for an ignored duplicate; otherwise it inserts
    // the row. The previous fake matched only INSERT INTO and silently skipped
    // INSERT OR IGNORE, which made integration tests invent false 409 conflicts.
    if (/^INSERT (?:OR IGNORE )?INTO/i.test(normalized)) {
      const match = normalized.match(/INSERT (?:OR IGNORE )?INTO (\w+)/i);
      if (match) {
        const table = match[1];
        if (!this.tables[table]) this.tables[table] = [];

        // Parse column names if provided
        const colMatch = normalized.match(/\((.*?)\)\s*VALUES/i);
        const colNames = colMatch
          ? colMatch[1].split(',').map((c) => c.replace(/["`\s]/g, ''))
          : null;

        const row: any = {};
        if (colNames) {
          colNames.forEach((col, idx) => {
            row[col] = params[idx];
          });
        } else {
          params.forEach((val, idx) => {
            row[`col_${idx}`] = val;
          });
        }

        this.tables[table].push(row);
        return [row];
      }
    }

    // UPDATE
    if (/^UPDATE/i.test(normalized)) {
      const match = normalized.match(/UPDATE (\w+)/i);
      if (match) {
        const table = match[1];
        const rows = this.tables[table] || [];

        if (normalized.includes('WHERE id = ?')) {
          const id = params[params.length - 1];
          const found = rows.find((r) => r.id === id);

          if (found && normalized.includes('status = ?')) {
            found.status = params[0];
          }
        }

        return [];
      }
    }

    // DELETE
    if (/^DELETE FROM/i.test(normalized)) {
      if (/^DELETE FROM sessions WHERE id = \? AND user_id = \? AND device_id = \?$/i.test(normalized)) {
        const [sessionId, userId, deviceId] = params;
        const rows = this.tables.sessions || [];
        const removed = rows.filter(row =>
          row.id === sessionId && row.user_id === userId && row.device_id === deviceId
        );
        this.tables.sessions = rows.filter(row => !removed.includes(row));
        return removed;
      }

      if (/^DELETE FROM sessions WHERE user_id = \? AND device_id = \?$/i.test(normalized)) {
        const [userId, deviceId] = params;
        const rows = this.tables.sessions || [];
        const removed = rows.filter(row => row.user_id === userId && row.device_id === deviceId);
        this.tables.sessions = rows.filter(row => !removed.includes(row));
        return removed;
      }

      if (/^DELETE FROM devices WHERE user_id = \? AND device_id = \?$/i.test(normalized)) {
        const [userId, deviceId] = params;
        const rows = this.tables.devices || [];
        const removed = rows.filter(row => row.user_id === userId && row.device_id === deviceId);
        this.tables.devices = rows.filter(row => !removed.includes(row));
        return removed;
      }

      if (/^DELETE FROM devices WHERE user_id = \? AND NOT EXISTS/i.test(normalized)) {
        const [userId, sessionUserId, now] = params;
        const rows = this.tables.devices || [];
        const removed = rows.filter(device =>
          device.user_id === userId &&
          !(this.tables.sessions || []).some(session =>
            session.user_id === sessionUserId &&
            session.device_id === device.device_id &&
            Number(session.expires_at) > Number(now)
          )
        );
        this.tables.devices = rows.filter(row => !removed.includes(row));
        return removed;
      }

      const match = normalized.match(/DELETE FROM (\w+)/i);
      if (match) {
        const table = match[1];

        if (this.tables[table]) {
          if (
            normalized.includes('WHERE id = ? AND version_id = ? AND day_of_week = ? AND slot_order = ?') &&
            normalized.includes('schedule_versions')
          ) {
            const [slotId, versionId, day, slot, activeVersionId, groupId] = params;
            const activeVersion = (this.tables.schedule_versions || []).some(
              (v) => v.id === activeVersionId && v.group_id === groupId && v.is_active === 1
            );
            if (activeVersion) {
              this.tables[table] = this.tables[table].filter(
                (r) => !(r.id === slotId && r.version_id === versionId &&
                  r.day_of_week === day && r.slot_order === slot)
              );
            }
          } else if (normalized.includes('WHERE version_id = ? AND day_of_week = ? AND slot_order = ?')) {
            const [versionId, day, slot] = params;
            const before = this.tables[table];
            const removed = before.filter(
              (r) =>
                r.version_id === versionId &&
                r.day_of_week === day &&
                r.slot_order === slot
            );
            this.tables[table] = before.filter(
              (r) =>
                !(
                  r.version_id === versionId &&
                  r.day_of_week === day &&
                  r.slot_order === slot
                )
            );
            return removed;
          } else if (
            normalized.includes('WHERE group_id = ? AND day_of_week = ? AND slot_order = ?')
          ) {
            const [groupId, day, slot] = params;

            this.tables[table] = this.tables[table].filter(
              (r) =>
                !(
                  r.group_id === groupId &&
                  r.day_of_week === day &&
                  r.slot_order === slot
                )
            );
          }
        }

        return [];
      }
    }

    // Server-authoritative group chat policy query (groups + active membership + current global role).
    if (normalized.includes('SELECT g.chat_policy, gm.role AS member_role, u.role AS global_role')) {
      const [userId, groupId] = params;
      const group = (this.tables.groups || []).find(row => row.id === groupId);
      const membership = (this.tables.group_members || []).find(row =>
        row.group_id === groupId && row.user_id === userId && row.status === 'ACTIVE'
      );
      const account = (this.tables.users || []).find(row => row.id === userId);
      if (!group || !membership || !account) return [];
      return [{
        chat_policy: group.chat_policy || 'MEMBERS',
        member_role: membership.role || 'STUDENT',
        global_role: account.role || 'STUDENT',
      }];
    }

    // SELECT
    if (/^SELECT/i.test(normalized)) {
      // These list reads contain correlated subqueries whose FROM appears before
      // the outer table. Resolve the outer table explicitly instead of mistaking
      // homework_completions / exam_completions / issue_comments for the list.
      if (normalized.includes('FROM homeworks h')) {
        const groupId = params[1];
        return (this.tables.homeworks || []).filter(row => row.group_id === groupId);
      }
      if (normalized.includes('FROM exams e')) {
        const groupId = params[1];
        return (this.tables.exams || []).filter(row => row.group_id === groupId);
      }
      if (normalized.includes('FROM events e')) {
        const [groupId, userId] = params;
        const dismissed = this.tables.user_dismissed_announcements || [];
        return (this.tables.events || []).filter(row => {
          const inScope = row.group_id === groupId || row.group_id === 'all';
          const hiddenForUser = row.group_id === 'all' &&
            String(row.category || '').toUpperCase() === 'ANNOUNCEMENT' &&
            dismissed.some(item => item.user_id === userId && item.event_id === row.id);
          return inScope && !hiddenForUser;
        });
      }
      if (normalized.includes('FROM issues i')) {
        const groupId = params[0];
        return (this.tables.issues || []).filter(row => row.group_id === groupId);
      }

      const fromMatch = normalized.match(/FROM (\w+)/i);
      if (!fromMatch) return [];

      const table = fromMatch[1];

      if (normalized.toLowerCase().includes('count(*) as total_count')) {
        const rows = [...(this.tables[table] || [])];
        if (table.toLowerCase() === 'events') {
          const [groupId, userId] = params;
          const dismissed = this.tables.user_dismissed_announcements || [];
          const visible = rows.filter(row => {
            const inScope = row.group_id === groupId || row.group_id === 'all';
            const isDismissedAnnouncement = row.group_id === 'all' &&
              String(row.category || '').toUpperCase() === 'ANNOUNCEMENT' &&
              dismissed.some(item => item.user_id === userId && item.event_id === row.id);
            return inScope && !isDismissedAnnouncement;
          });
          return [{ total_count: visible.length }];
        }

        const groupId = params[0];
        return [{
          total_count: rows.filter(row => row.group_id === groupId).length
        }];
      }

      if (table.toLowerCase() === 'sessions' && normalized.includes('COUNT(DISTINCT device_id)')) {
        const [userId, now, excludedDeviceId] = params;
        const devices = new Set(
          (this.tables.sessions || [])
            .filter(row =>
              row.user_id === userId &&
              Number(row.expires_at) > Number(now) &&
              row.device_id !== excludedDeviceId
            )
            .map(row => row.device_id)
        );
        return [{ count: devices.size }];
      }

      let rows = [...(this.tables[table] || [])];

      // Match the aliased academic list queries' parameter order exactly.
      // Homework/exam reads bind userId for completion subqueries before groupId.
      if (table.toLowerCase() === 'homeworks' && normalized.includes('h.group_id = ?')) {
        const groupId = params[1];
        rows = rows.filter(row => row.group_id === groupId);
      } else if (table.toLowerCase() === 'exams' && normalized.includes('e.group_id = ?')) {
        const groupId = params[1];
        rows = rows.filter(row => row.group_id === groupId);
      } else if (table.toLowerCase() === 'events' && normalized.includes('e.group_id = ?')) {
        const [groupId, userId] = params;
        const dismissed = this.tables.user_dismissed_announcements || [];
        rows = rows.filter(row => {
          const inScope = row.group_id === groupId || row.group_id === 'all';
          const isDismissedAnnouncement = row.group_id === 'all' &&
            String(row.category || '').toUpperCase() === 'ANNOUNCEMENT' &&
            dismissed.some(item => item.user_id === userId && item.event_id === row.id);
          return inScope && !isDismissedAnnouncement;
        });
      }

      if (table.toLowerCase() === 'teacher_assignments' && normalized.includes('teacher_id = ? AND group_id = ?')) {
        const [teacherId, groupId, subjectId, canonSub] = params;
        return (this.tables.teacher_assignments || []).filter(r =>
          r.teacher_id === teacherId &&
          r.group_id === groupId &&
          (r.subject_id === subjectId || String(r.subject_id || '').toLowerCase() === canonSub)
        );
      }

      if (normalized.includes("type = 'TEMP_PASSWORD'")) {
        rows = rows.filter((row) => row.type === 'TEMP_PASSWORD');
      }
      if (normalized.includes("type = 'RECOVERY_CODE'")) {
        rows = rows.filter((row) => row.type === 'RECOVERY_CODE');
      }

      // Device management: return only active per-installation sessions.
      if (table.toLowerCase() === 'sessions' && normalized.includes('LEFT JOIN devices')) {
        const [userId, now] = params;
        const activeSessions = (this.tables.sessions || []).filter(
          row => row.user_id === userId && Number(row.expires_at) > Number(now)
        );
        const deviceIds = [...new Set(activeSessions.map(row => row.device_id))];
        return deviceIds.map(deviceId => {
          const latest = activeSessions
            .filter(row => row.device_id === deviceId)
            .reduce((a, b) => Number(a.created_at) > Number(b.created_at) ? a : b);
          const device = (this.tables.devices || []).find(
            row => row.user_id === userId && row.device_id === deviceId
          ) || {};
          return {
            deviceId,
            platform: device.platform || 'Android',
            appVersion: device.app_version || '',
            lastSeen: latest.created_at,
            connectedAt: latest.created_at,
          };
        });
      }

      if (table.toLowerCase() === 'sessions' && /^SELECT 1 FROM sessions WHERE user_id = \? AND device_id = \? AND expires_at > \?/i.test(normalized)) {
        const [userId, deviceId, now] = params;
        const active = (this.tables.sessions || []).some(row =>
          row.user_id === userId && row.device_id === deviceId && Number(row.expires_at) > Number(now)
        );
        return active ? [{ 1: 1 }] : [];
      }

      // Handle JOIN query for sessions and users
      if (table.toLowerCase() === 'sessions' && normalized.includes('JOIN users')) {
        const tokenHash = params[0];

        const matchingSessions = (this.tables.sessions || []).filter(
          (s) => s.refresh_token_hash === tokenHash
        );

        return matchingSessions.map((s) => {
          const user = (this.tables.users || []).find((u) => u.id === s.user_id) || {};

          return {
            id: s.id,
            user_id: s.user_id,
            device_id: s.device_id,
            expires_at: s.expires_at,
            phone_number: user.phone_number,
            full_name: user.full_name,
            grade_id: user.grade_id,
            section_id: user.section_id,
            role: user.role || 'MEMBER',
          };
        });
      }

      if (normalized.includes('phone_number = ?')) {
        const phone = params[0];
        rows = rows.filter((r) => r.phone_number === phone);
      }

      if (
        normalized.includes('refresh_token_hash = ?') ||
        normalized.includes('token = ?')
      ) {
        const tokenHash = params[0];

        rows = rows.filter(
          (r) =>
            r.refresh_token_hash === tokenHash ||
            r.id === tokenHash
        );
      }

      if (
        normalized.includes('group_id = ?') &&
        !normalized.includes('user_id = ?')
      ) {
        const groupId = params[0];
        rows = rows.filter((r) => r.group_id === groupId);
      }

      if (/\bid = \?/.test(normalized)) {
        const id = params[0];
        rows = rows.filter((r) => r.id === id);
      }

      if (normalized.includes('checksum = ?')) {
        const checksum = params[0];
        rows = rows.filter((r) => r.checksum === checksum);
      }

      if (table.toLowerCase() === 'group_members') {
        const groupId = params[0];
        // Schedule voting snapshots query all active members in a group, not one user's membership.
        if (normalized.includes('SELECT user_id FROM group_members') && !normalized.includes('user_id = ?')) {
          return (this.tables.group_members || [])
            .filter(m => m.group_id === groupId && m.status === 'ACTIVE' && m.role !== 'BANNED')
            .map(m => ({ user_id: m.user_id }));
        }

        // Other member checks are scoped to the current user.
        const userId = params[1];
        return (this.tables.group_members || []).filter(
          (m) =>
            m.group_id === groupId &&
            m.user_id === userId &&
            (m.status === 'ACTIVE' || !m.status)
        );
      }

      if (normalized.includes('user_id = ? AND group_id = ?')) {
        const [userId, groupId] = params;

        rows = rows.filter(
          (r) =>
            r.user_id === userId &&
            r.group_id === groupId
        );
      }

      if (normalized.includes('COUNT(*)') && normalized.includes('schedule_slots')) {
        const count = this.tables.schedule_slots?.length || 0;
        return [{ count }];
      }

      if (normalized.includes('WHERE grade_id = ? AND section_id = ?')) {
        const [gradeId, sectionId] = params;

        rows = rows.filter(
          (r) =>
            r.grade_id === gradeId &&
            r.section_id === sectionId
        );
      }

      return rows;
    }

    return [];
  }
}

describe('End-to-End System Integration Flow', () => {
  let env: Env;
  let mockDb: MockD1Database;
  let token = '';

  beforeEach(() => {
    mockDb = new MockD1Database();

    // Prepopulate system group & subjects for grade 10 A
    mockDb.tables.groups.push({
      id: 'class_10_A',
      name: 'الصف الأول الثانوي (أ)',
      grade_id: 10,
      section_id: 'A',
      group_type: 'CLASS',
      avatar_url: null,
      created_at: Date.now(),
    });

    mockDb.tables.subjects.push({
      id: 'sub_math',
      grade_id: 10,
      name_ar: 'الرياضيات',
      name_en: 'Mathematics',
      icon_name: 'calculate',
      color_hex: '#1E88E5',
    });

    mockDb.tables.subjects.push({
      id: 'sub_science',
      grade_id: 10,
      name_ar: 'العلوم',
      name_en: 'Science',
      icon_name: 'science',
      color_hex: '#43A047',
    });

    env = {
      DB: mockDb as any,
      CHAT: {
        idFromName: () => 'mock-id',
        get: () => ({
          fetch: async (request: Request) => {
            if (new URL(request.url).pathname === '/rate-limit') return new Response(JSON.stringify({ success: true, allowed: true }), { status: 200, headers: { 'Content-Type': 'application/json' } });
            return new Response(JSON.stringify({ success: true }), { status: 200, headers: { 'Content-Type': 'application/json' } });
          },
        }),
      } as any,
      JWT_SECRET: 'test-jwt-secret-key-12345678901234567890',
      PASSWORD_PEPPER: 'test-pepper-123',
    };
  });

  it('executes the full lifecycle: Register -> Login -> Group -> Schedule -> Media Upload -> Content -> Homework -> Exam -> Issue -> Chat', async () => {
    // 1. Register User
    const regReq = new Request('http://localhost/api/v1/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        fullName: 'عمر خالد المنصوري',
        phoneNumber: '771234567',
        password: 'Password@123',
        gradeId: 10,
        sectionId: 'A',
        role: 'STUDENT',
        deviceId: 'device-test-123',
      }),
    });

    const regRes = await app.fetch(regReq, env, {} as any);
    const regJson = (await regRes.json()) as any;

    expect(regRes.status).toBe(200);
    expect(regJson.token).toBeDefined();
    expect(regJson.user.fullName).toBe('عمر خالد المنصوري');

    token = regJson.token;

    // Automatically ensure group membership is active for the test user
    mockDb.tables.group_members.push({
      id: 'mem_1',
      group_id: 'class_10_A',
      user_id: regJson.user.id,
      role: 'STUDENT',
      status: 'ACTIVE',
      joined_at: Date.now(),
    });

    // This class has multiple eligible voters, so the schedule proposal remains
    // pending for the unified community-decision quorum instead of auto-applying.
    mockDb.tables.group_members.push({
      id: 'mem_2',
      group_id: 'class_10_A',
      user_id: 'usr_second_voter',
      role: 'STUDENT',
      status: 'ACTIVE',
      joined_at: Date.now(),
    });

    // 2. Login User
    const loginReq = new Request('http://localhost/api/v1/auth/login', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        phoneNumber: '771234567',
        password: 'Password@123',
        deviceId: 'device-test-123',
      }),
    });

    const loginRes = await app.fetch(loginReq, env, {} as any);
    const loginJson = (await loginRes.json()) as any;

    expect(loginRes.status).toBe(200);
    expect(loginJson.token).toBeDefined();

    // Logging in again from the same installation replaces the previous session token.
    token = loginJson.token;

    const authHeaders = {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
    };

    // Verify the account can register exactly three distinct installations.
    for (const deviceId of ['device-test-002', 'device-test-003']) {
      const additionalLogin = await app.fetch(new Request('http://localhost/api/v1/auth/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          phoneNumber: '771234567',
          password: 'Password@123',
          deviceId,
          platform: 'Android',
          appVersion: '1.2.0-staging',
        }),
      }), env, {} as any);
      expect(additionalLogin.status).toBe(200);
    }

    const fourthDeviceLogin = await app.fetch(new Request('http://localhost/api/v1/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phoneNumber: '771234567',
        password: 'Password@123',
        deviceId: 'device-test-004',
        platform: 'Android',
        appVersion: '1.2.0-staging',
      }),
    }), env, {} as any);
    expect(fourthDeviceLogin.status).toBe(403);
    expect(await fourthDeviceLogin.json()).toMatchObject({
      success: false,
      error: { code: 'DEVICE_LIMIT_REACHED' },
    });

    const devicesResponse = await app.fetch(new Request('http://localhost/api/v1/auth/devices', {
      method: 'GET',
      headers: authHeaders,
    }), env, {} as any);
    const devicesBody = await devicesResponse.json() as any;
    expect(devicesResponse.status).toBe(200);
    expect(devicesBody.activeDevicesCount).toBe(3);
    expect(devicesBody.maxActiveDevices).toBe(3);

    const revokeOldDevice = await app.fetch(new Request(
      'http://localhost/api/v1/auth/devices/device-test-002',
      { method: 'DELETE', headers: authHeaders }
    ), env, {} as any);
    expect(revokeOldDevice.status).toBe(200);

    const replacementLogin = await app.fetch(new Request('http://localhost/api/v1/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phoneNumber: '771234567',
        password: 'Password@123',
        deviceId: 'device-test-004',
        platform: 'Android',
        appVersion: '1.2.0-staging',
      }),
    }), env, {} as any);
    expect(replacementLogin.status).toBe(200);

    const devicesAfterReplacement = await app.fetch(new Request('http://localhost/api/v1/auth/devices', {
      method: 'GET',
      headers: authHeaders,
    }), env, {} as any);
    const devicesAfterBody = await devicesAfterReplacement.json() as any;
    expect(devicesAfterReplacement.status).toBe(200);
    expect(devicesAfterBody.activeDevicesCount).toBe(3);
    expect(devicesAfterBody.devices.some((device: any) => device.deviceId === 'device-test-004')).toBe(true);
    expect(devicesAfterBody.devices.some((device: any) => device.deviceId === 'device-test-002')).toBe(false);

    // 3. Get User Profile & Groups
    const profileReq = new Request('http://localhost/api/v1/me', {
      method: 'GET',
      headers: authHeaders,
    });

    const profileRes = await app.fetch(profileReq, env, {} as any);
    expect(profileRes.status).toBe(200);

    const groupsReq = new Request('http://localhost/api/v1/groups', {
      method: 'GET',
      headers: authHeaders,
    });

    const groupsRes = await app.fetch(groupsReq, env, {} as any);
    expect(groupsRes.status).toBe(200);

    // 4. Schedule permissions & CRUD

    // 4A. Initial schedule setup: Any student can populate slots when the schedule is empty.
    const initialScheduleReq = new Request(
      'http://localhost/api/v1/schedule/class_10_A/slots',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          dayOfWeek: 1,
          slotOrder: 1,
          subjectId: 'sub_math',
          startTime: '08:00',
          endTime: '08:45',
        }),
      }
    );

    const initialScheduleRes = await app.fetch(
      initialScheduleReq,
      env,
      {} as any
    );
    expect(initialScheduleRes.status).toBe(200);

    // 4B. Once the schedule exists, normal students CANNOT edit official slots directly.
    const studentScheduleReq = new Request(
      'http://localhost/api/v1/schedule/class_10_A/slots',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          dayOfWeek: 2,
          slotOrder: 2,
          subjectId: 'sub_math',
          startTime: '09:00',
          endTime: '09:45',
        }),
      }
    );

    const studentScheduleRes = await app.fetch(
      studentScheduleReq,
      env,
      {} as any
    );

    expect(studentScheduleRes.status).toBe(403);

    const studentScheduleJson = (await studentScheduleRes.json()) as any;
    expect(studentScheduleJson.success).not.toBe(true);

    // 4C. The student can submit a schedule-change proposal instead.
    const proposalReq = new Request(
      'http://localhost/api/v1/schedule/proposals',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          dayOfWeek: 1,
          slotOrder: 1,
          oldSubjectId: 'sub_science',
          newSubjectId: 'sub_science',
          reason: 'يوجد تعارض في الحصة الأولى ونحتاج نقل الرياضيات إلى هذا الموعد.',
        }),
      }
    );

    const proposalRes = await app.fetch(
      proposalReq,
      env,
      {} as any
    );

    const proposalJson = (await proposalRes.json()) as any;

    expect(proposalRes.status).toBe(200);
    expect(proposalJson.success).toBe(true);
    expect(proposalJson.proposalId).toBeDefined();

    // Verify that the proposal was actually stored.
    expect(mockDb.tables.schedule_proposals).toHaveLength(1);
    expect(mockDb.tables.schedule_proposals[0]).toMatchObject({
      group_id: 'class_10_A',
      proposed_by: regJson.user.id,
      day_of_week: 1,
      slot_order: 1,
      old_subject_id: 'sub_math',
      new_subject_id: 'sub_science',
      status: 'PENDING',
    });

    // 4C. A verified teacher or admin MAY directly modify the official schedule (Point 21).
    const member = mockDb.tables.group_members.find(
      (m) =>
        m.id === 'mem_1' &&
        m.user_id === regJson.user.id
    );

    expect(member).toBeDefined();

    // Promote to TEACHER for the schedule-manager portion of this integration test.
    member.role = 'TEACHER';

    const managerAddSlotReq = new Request(
      'http://localhost/api/v1/schedule/class_10_A/slots',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          dayOfWeek: 1,
          slotOrder: 1,
          subjectId: 'sub_math',
          startTime: '08:00',
          endTime: '08:45',
        }),
      }
    );

    const managerAddSlotRes = await app.fetch(
      managerAddSlotReq,
      env,
      {} as any
    );

    const managerAddSlotJson = (await managerAddSlotRes.json()) as any;

    expect(managerAddSlotRes.status).toBe(200);
    expect(managerAddSlotJson.success).toBe(true);
    expect(managerAddSlotJson.slotId).toBeDefined();

    expect(mockDb.tables.schedule_versions).toHaveLength(1);
    expect(mockDb.tables.schedule_slots).toHaveLength(1);

    // 4D. Schedule manager can delete the official slot.
    const deleteSlotReq = new Request(
      'http://localhost/api/v1/schedule/class_10_A/slots/1/1',
      {
        method: 'DELETE',
        headers: authHeaders,
      }
    );

    const deleteSlotRes = await app.fetch(
      deleteSlotReq,
      env,
      {} as any
    );

    const deleteSlotJson = (await deleteSlotRes.json()) as any;

    expect(deleteSlotRes.status).toBe(200);
    expect(deleteSlotJson.success).toBe(true);
    expect(mockDb.tables.schedule_slots).toHaveLength(0);

    // Return the member to the real student's role for the remainder
    // of the end-to-end lifecycle.
    member.role = 'STUDENT';

    // 4E. Group members, including students, can still read the schedule.
    const getScheduleReq = new Request(
      'http://localhost/api/v1/schedule/class_10_A',
      {
        method: 'GET',
        headers: authHeaders,
      }
    );

    const getScheduleRes = await app.fetch(
      getScheduleReq,
      env,
      {} as any
    );

    expect(getScheduleRes.status).toBe(200);

    // 5. Upload Media with Valid JPEG Magic Numbers (FF D8 FF ...)
    const validJpegBytes = new Uint8Array([
      0xff,
      0xd8,
      0xff,
      0xe0,
      0x00,
      0x10,
      0x4a,
      0x46,
      0x49,
      0x46,
      0x00,
      0x01,
      0x01,
      0x01,
      0x00,
      0x60,
    ]);

    const uploadReq = new Request(
      'http://localhost/api/v1/media/upload',
      {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'image/jpeg',
        },
        body: validJpegBytes.buffer,
      }
    );

    const uploadRes = await app.fetch(
      uploadReq,
      env,
      {} as any
    );

    const uploadJson = (await uploadRes.json()) as any;

    expect(uploadRes.status).toBe(200);
    expect(uploadJson.success).toBe(true);
    expect(uploadJson.url).toContain('/api/v1/media/');

    // 6. Create Content / Lesson with uploaded Media
    const contentReq = new Request(
      'http://localhost/api/v1/content',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          date: '2026-10-01',
          title: 'درس المعادلات التربيعية',
          description: 'شرح طريقة إكمال المربع والحل بالدستور',
          mediaUrls: [uploadJson.url],
        }),
      }
    );

    const contentRes = await app.fetch(
      contentReq,
      env,
      {} as any
    );

    expect(contentRes.status).toBe(200);

    // 7. Create Homework (Student is blocked with 403; assigned TEACHER succeeds)
    const studentBlockedHwRes = await app.fetch(
      new Request('http://localhost/api/v1/homeworks', {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          dueDate: '2026-10-03',
          title: 'محاولة طالب غير مصرح بها',
        }),
      }),
      env,
      {} as any
    );
    expect(studentBlockedHwRes.status).toBe(403);

    const registeredUser = (mockDb.tables.users || []).find(row => row.id === member!.user_id);
    if (registeredUser) registeredUser.role = 'TEACHER';
    member!.role = 'TEACHER';
    mockDb.tables.teacher_assignments.push({
      id: 'ta_int_1',
      teacher_id: member!.user_id,
      group_id: 'class_10_A',
      subject_id: 'sub_math',
    });

    const hwReq = new Request(
      'http://localhost/api/v1/homeworks',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          dueDate: '2026-10-03',
          title: 'واجب ص 45 تدريب 1 و 2',
          description: 'حل المسائل في دفتر الواجبات',
        }),
      }
    );

    const hwRes = await app.fetch(
      hwReq,
      env,
      {} as any
    );

    expect(hwRes.status).toBe(200);

    if (registeredUser) registeredUser.role = 'STUDENT';
    member!.role = 'STUDENT';

    const getHwReq = new Request(
      'http://localhost/api/v1/homeworks?groupId=class_10_A',
      {
        method: 'GET',
        headers: authHeaders,
      }
    );

    const getHwRes = await app.fetch(
      getHwReq,
      env,
      {} as any
    );

    expect(getHwRes.status).toBe(200);
    const getHwJson = await getHwRes.json() as {
      success: boolean;
      totalCount: number;
      homeworks: unknown[];
    };
    expect(getHwJson.success).toBe(true);
    expect(getHwJson.totalCount).toBe(getHwJson.homeworks.length);
    expect(getHwJson.totalCount).toBe(1);

    // 8. Create Exam
    const examReq = new Request(
      'http://localhost/api/v1/exams',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          date: '2026-10-15',
          title: 'اختبار شهري أول',
          topics: 'الوحدة الأولى كاملة',
        }),
      }
    );

    const examRes = await app.fetch(
      examReq,
      env,
      {} as any
    );

    expect(examRes.status).toBe(200);

    const getExamsRes = await app.fetch(
      new Request('http://localhost/api/v1/exams?groupId=class_10_A', {
        method: 'GET',
        headers: authHeaders,
      }),
      env,
      {} as any
    );
    expect(getExamsRes.status).toBe(200);
    const getExamsJson = await getExamsRes.json() as {
      success: boolean;
      totalCount: number;
      exams: unknown[];
    };
    expect(getExamsJson.success).toBe(true);
    expect(getExamsJson.totalCount).toBe(getExamsJson.exams.length);
    expect(getExamsJson.totalCount).toBe(1);

    // 9. Create Issue & Add Comment
    const issueReq = new Request(
      'http://localhost/api/v1/issues',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          groupId: 'class_10_A',
          subjectId: 'sub_math',
          title: 'استفسار حول قانون المميز',
          description: 'متى يكون الجذران متساويين؟',
        }),
      }
    );

    const issueRes = await app.fetch(
      issueReq,
      env,
      {} as any
    );

    const issueJson = (await issueRes.json()) as any;

    expect(issueRes.status).toBe(200);

    const getIssuesRes = await app.fetch(
      new Request('http://localhost/api/v1/issues?groupId=class_10_A', {
        method: 'GET',
        headers: authHeaders,
      }),
      env,
      {} as any
    );
    expect(getIssuesRes.status).toBe(200);
    const getIssuesJson = await getIssuesRes.json() as {
      success: boolean;
      totalCount: number;
      issues: unknown[];
    };
    expect(getIssuesJson.success).toBe(true);
    expect(getIssuesJson.totalCount).toBe(getIssuesJson.issues.length);
    expect(getIssuesJson.totalCount).toBe(1);

    const commentReq = new Request(
      `http://localhost/api/v1/issues/${issueJson.issueId || issueJson.id || 'iss_1'}/comments`,
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          comment: 'عندما يكون المميز b^2 - 4ac مساوياً للصفر.',
        }),
      }
    );

    const commentRes = await app.fetch(
      commentReq,
      env,
      {} as any
    );

    expect(commentRes.status).toBe(200);

    // 10. Post Group Chat Message & Retrieve
    const chatMsgReq = new Request(
      'http://localhost/api/v1/groups/class_10_A/messages',
      {
        method: 'POST',
        headers: authHeaders,
        body: JSON.stringify({
          messageText: 'السلام عليكم يا شباب، متى موعد تسليم الواجب؟',
        }),
      }
    );

    const chatMsgRes = await app.fetch(
      chatMsgReq,
      env,
      {} as any
    );

    expect(chatMsgRes.status).toBe(200);

    const getChatReq = new Request(
      'http://localhost/api/v1/groups/class_10_A/messages',
      {
        method: 'GET',
        headers: authHeaders,
      }
    );

    const getChatRes = await app.fetch(
      getChatReq,
      env,
      {} as any
    );

    expect(getChatRes.status).toBe(200);
  });
});