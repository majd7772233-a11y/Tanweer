import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import {
  ATTENDANCE_TIME_ZONE,
  addAttendanceDays,
  getAttendanceDateKey,
  getAttendanceDayWindow,
  handleCorrectAttendanceRecord,
  handleGetAttendanceRoster,
  handleGetMyAttendanceStatus,
  handleStudentAttendanceCheckIn,
  handleUpdateAttendanceSetting,
} from '../src/services/attendance';

type Row = Record<string, any>;

class FakeAttendanceStatement {
  values: unknown[] = [];
  constructor(readonly db: FakeAttendanceDb, readonly sql: string) {}
  bind(...values: unknown[]) { this.values = values; return this; }
  async first<T>() { return this.db.first(this.sql, this.values) as T | null; }
  async all<T>() { return { results: this.db.all(this.sql, this.values) as T[] }; }
  async run() { return this.db.run(this.sql, this.values); }
}

class FakeAttendanceDb {
  group = {
    id: 'class_10_A', name: 'العاشر أ', type: 'CLASS',
    academic_year_id: 'year_2026', grade_id: 10, section_id: 'A',
  };
  users: Row[] = [
    { id: 'student_1', role: 'STUDENT', full_name: 'طالب تجريبي', status: 'ACTIVE' },
    { id: 'teacher_1', role: 'TEACHER', full_name: 'أستاذ أول', status: 'ACTIVE' },
    { id: 'teacher_2', role: 'VERIFIED_TEACHER', full_name: 'أستاذ ثان', status: 'ACTIVE' },
    { id: 'admin_1', role: 'ADMIN', full_name: 'مدير المدرسة', status: 'ACTIVE' },
  ];
  memberships: Row[] = [
    { group_id: 'class_10_A', user_id: 'student_1', status: 'ACTIVE', role: 'STUDENT' },
    { group_id: 'class_10_A', user_id: 'teacher_1', status: 'ACTIVE', role: 'TEACHER' },
    { group_id: 'class_10_A', user_id: 'teacher_2', status: 'ACTIVE', role: 'VERIFIED_TEACHER' },
  ];
  assignments: Row[] = [
    { group_id: 'class_10_A', teacher_id: 'teacher_1', subject_id: 'math' },
    { group_id: 'class_10_A', teacher_id: 'teacher_1', subject_id: 'science' },
    { group_id: 'class_10_A', teacher_id: 'teacher_2', subject_id: 'arabic' },
  ];
  setting: Row = { group_id: 'class_10_A', is_enabled: 0, timezone: ATTENDANCE_TIME_ZONE, updated_at: 1 };
  settingEvents: Row[] = [];
  records: Row[] = [];
  notifications: Row[] = [];
  audit: Row[] = [];
  lastChanges = 0;
  serial = 0;

  prepare(sql: string) { return new FakeAttendanceStatement(this, sql); }

  async batch(statements: FakeAttendanceStatement[]) {
    const results = [];
    for (const statement of statements) results.push(await statement.run());
    return results;
  }

  first(sql: string, values: unknown[]): Row | null {
    if (sql.includes('SELECT 1 AS active FROM group_members')) {
      const [groupId, userId] = values as string[];
      const member = this.memberships.find(row => row.group_id === groupId && row.user_id === userId && row.status === 'ACTIVE');
      const user = this.users.find(row => row.id === userId && row.status === 'ACTIVE');
      return member && user ? { active: 1 } : null;
    }
    if (sql.includes('FROM attendance_settings')) {
      return this.setting ? { ...this.setting } : null;
    }
    if (sql.includes('FROM attendance_records')) {
      const [groupId, studentId, date] = values as string[];
      const row = this.records.find(item =>
        item.group_id === groupId && item.student_id === studentId && item.attendance_date === date
      );
      return row ? { ...row } : null;
    }
    if (sql.includes('SELECT 1 AS assigned FROM teacher_assignments')) {
      const [groupId, teacherId] = values as string[];
      const assigned = this.assignments.some(row => row.group_id === groupId && row.teacher_id === teacherId);
      const member = this.memberships.some(row => row.group_id === groupId && row.user_id === teacherId && row.status === 'ACTIVE');
      const teacher = this.users.some(row =>
        row.id === teacherId && ['TEACHER', 'VERIFIED_TEACHER'].includes(row.role) && row.status === 'ACTIVE'
      );
      return assigned && member && teacher ? { assigned: 1 } : null;
    }
    if (sql.includes('SELECT g.id, g.name FROM groups')) {
      return values[0] === this.group.id ? { id: this.group.id, name: this.group.name } : null;
    }
    if (sql.includes('SELECT u.id FROM group_members gm JOIN users u')) {
      const [groupId, studentId] = values as string[];
      const member = this.memberships.some(row => row.group_id === groupId && row.user_id === studentId && row.status === 'ACTIVE');
      const student = this.users.find(row => row.id === studentId && row.status === 'ACTIVE' &&
        ['STUDENT', 'MEMBER', 'MODERATOR'].includes(row.role));
      return member && student ? { id: studentId } : null;
    }
    return null;
  }

  all(sql: string, values: unknown[]): Row[] {
    if (sql.includes('FROM groups g JOIN group_sections gs')) {
      if (sql.includes('gs.grade_id = ?')) {
        const [gradeId, sectionId] = values as any[];
        return gradeId === this.group.grade_id && String(sectionId).toUpperCase() === this.group.section_id
          ? [this.groupRow()]
          : [];
      }
      if (sql.includes('WHERE g.id = ?')) {
        return values[0] === this.group.id ? [this.groupRow()] : [];
      }
      return [this.groupRow()];
    }
    if (sql.includes('FROM teacher_assignments ta JOIN groups g')) {
      const [teacherId] = values as string[];
      return this.assignments.filter(row => row.teacher_id === teacherId)
        .map(() => ({ ...this.groupRow(), assigned_subject_count: 2 }));
    }
    if (sql.includes('FROM group_members gm JOIN users u') && sql.includes('ORDER BY u.full_name')) {
      return this.memberships.filter(row => row.group_id === this.group.id && row.status === 'ACTIVE')
        .map(member => this.users.find(user => user.id === member.user_id))
        .filter((user): user is Row => !!user && ['STUDENT', 'MEMBER', 'MODERATOR'].includes(user.role))
        .map(user => ({ id: user.id, full_name: user.full_name, role: user.role }));
    }
    if (sql.includes('FROM attendance_records WHERE group_id = ?')) {
      const [groupId, fromDate, toDate] = values as string[];
      return this.records.filter(row =>
        row.group_id === groupId && row.attendance_date >= fromDate && row.attendance_date <= toDate
      ).map(row => ({ ...row }));
    }
    if (sql.includes('FROM attendance_setting_events')) {
      const [groupId, before] = values as number[] | string[];
      return this.settingEvents.filter(row => row.group_id === groupId && row.changed_at < Number(before))
        .sort((a, b) => a.changed_at - b.changed_at).map(row => ({ ...row }));
    }
    return [];
  }

  private groupRow() {
    return {
      group_id: this.group.id, group_name: this.group.name,
      grade_id: this.group.grade_id, section_id: this.group.section_id,
      is_enabled: this.setting.is_enabled, timezone: this.setting.timezone,
    };
  }

  async run(sql: string, values: unknown[]) {
    let changes = 0;
    if (sql.startsWith('INSERT OR IGNORE INTO attendance_records')) {
      const [id, studentId, date, checkedInAt, updatedBy, createdAt, updatedAt,
        gradeId, sectionId, memberId, groupId] = values as any[];
      const exists = this.records.some(row =>
        row.group_id === groupId && row.student_id === studentId && row.attendance_date === date
      );
      const member = this.memberships.some(row =>
        row.group_id === groupId && row.user_id === memberId && row.status === 'ACTIVE'
      );
      const student = this.users.find(row => row.id === studentId && row.status === 'ACTIVE' &&
        ['STUDENT', 'MEMBER', 'MODERATOR'].includes(row.role));
      if (!exists && member && student && this.setting.is_enabled === 1 &&
          gradeId === this.group.grade_id && sectionId.toUpperCase() === this.group.section_id) {
        this.records.push({
          id, group_id: groupId, student_id: studentId, attendance_date: date,
          status: 'PRESENT', checked_in_at: checkedInAt, source: 'STUDENT_CHECK_IN',
          updated_by: updatedBy, created_at: createdAt, updated_at: updatedAt,
        });
        changes = 1;
      }
    } else if (sql.startsWith('INSERT INTO user_notifications')) {
      if (this.lastChanges === 1 && sql.includes('ATTENDANCE_CHECKIN')) {
        for (const teacherId of new Set(this.assignments.filter(row => row.group_id === this.group.id).map(row => row.teacher_id))) {
          const teacher = this.users.find(row => row.id === teacherId && row.status === 'ACTIVE');
          const member = this.memberships.some(row => row.group_id === this.group.id && row.user_id === teacherId && row.status === 'ACTIVE');
          if (teacher && member && ['TEACHER', 'VERIFIED_TEACHER'].includes(teacher.role)) {
            this.notifications.push({
              id: 'notification_' + (++this.serial), user_id: teacherId, related_id: this.records[0]?.id,
            });
            changes++;
          }
        }
      }
    } else if (sql.startsWith('INSERT INTO attendance_settings')) {
      const [groupId, enabled, timezone, updatedBy, createdAt, updatedAt] = values as any[];
      if (this.setting.is_enabled !== enabled) {
        this.setting = { group_id: groupId, is_enabled: enabled, timezone, updated_by: updatedBy, created_at: createdAt, updated_at: updatedAt };
        changes = 1;
      }
    } else if (sql.startsWith('INSERT INTO attendance_setting_events')) {
      if (this.lastChanges === 1) {
        const [id, groupId, enabled, changedBy, changedAt] = values as any[];
        this.settingEvents.push({ id, group_id: groupId, is_enabled: enabled, changed_by: changedBy, changed_at: changedAt });
        changes = 1;
      }
    } else if (sql.startsWith('INSERT INTO role_audit_log')) {
      if (this.lastChanges === 1) {
        this.audit.push({ sql, values });
        changes = 1;
      }
    } else if (sql.startsWith('INSERT INTO attendance_records')) {
      const [id, groupId, studentId, date, status, checkedInAt, source, updatedBy, createdAt, updatedAt] = values as any[];
      const existing = this.records.find(row =>
        row.group_id === groupId && row.student_id === studentId && row.attendance_date === date
      );
      if (existing) {
        Object.assign(existing, { status, checked_in_at: checkedInAt, source, updated_by: updatedBy, updated_at: updatedAt });
      } else {
        this.records.push({
          id, group_id: groupId, student_id: studentId, attendance_date: date,
          status, checked_in_at: checkedInAt, source, updated_by: updatedBy, created_at: createdAt, updated_at: updatedAt,
        });
      }
      changes = 1;
    }
    this.lastChanges = changes;
    return { meta: { changes } };
  }
}


function attendanceUser(role: string, userId?: string): UserContext {
  const id = userId || (
    role === 'ADMIN' ? 'admin_1' :
    role === 'TEACHER' ? 'teacher_1' : 'student_1'
  );
  return {
    userId: id, phoneNumber: '777000000', fullName: id,
    gradeId: 10, sectionId: 'A', role, defaultGroupId: 'class_10_A',
  };
}

describe('Attendance local date and school-day boundaries', () => {
  it('uses Asia/Aden calendar dates instead of the device/server UTC date', () => {
    expect(getAttendanceDateKey(Date.parse('2026-12-01T20:59:59.999Z'))).toBe('2026-12-01');
    expect(getAttendanceDateKey(Date.parse('2026-12-01T21:00:00.000Z'))).toBe('2026-12-02');
  });

  it('opens at local midnight and closes exactly at the next local midnight', () => {
    const window = getAttendanceDayWindow('2026-12-01');
    expect(window.opensAt).toBe(Date.parse('2026-11-30T21:00:00.000Z'));
    expect(window.closesAt).toBe(Date.parse('2026-12-01T21:00:00.000Z'));
    expect(window.closesAt - window.opensAt).toBe(24 * 60 * 60 * 1000);
  });
});

describe('Attendance student check-in', () => {
  it('keeps attendance disabled by default and does not expose the check-in action', async () => {
    const db = new FakeAttendanceDb();
    const response = await handleGetMyAttendanceStatus(attendanceUser('STUDENT'), { DB: db } as unknown as Env);
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.enabled).toBe(false);
    expect(body.status).toBe('DISABLED');
    expect(body.groupId).toBe(db.group.id);
  });

  it('creates one check-in and notifies each assigned teacher once, not each subject assignment', async () => {
    const db = new FakeAttendanceDb();
    db.setting.is_enabled = 1;
    const student = attendanceUser('STUDENT');
    const first = await handleStudentAttendanceCheckIn(student, { DB: db } as unknown as Env);
    const firstBody = await first.json() as any;
    expect(first.status).toBe(201);
    expect(firstBody.created).toBe(true);
    expect(firstBody.status).toBe('PRESENT');
    expect(db.records).toHaveLength(1);
    expect(db.notifications).toHaveLength(2);
    expect(new Set(db.notifications.map(row => row.user_id))).toEqual(new Set(['teacher_1', 'teacher_2']));

    const retry = await handleStudentAttendanceCheckIn(student, { DB: db } as unknown as Env);
    const retryBody = await retry.json() as any;
    expect(retry.status).toBe(200);
    expect(retryBody.created).toBe(false);
    expect(retryBody.alreadyRecorded).toBe(true);
    expect(db.records).toHaveLength(1);
    expect(db.notifications).toHaveLength(2);
  });

  it('rejects check-in immediately when attendance has been switched off', async () => {
    const db = new FakeAttendanceDb();
    db.setting.is_enabled = 0;
    const response = await handleStudentAttendanceCheckIn(attendanceUser('STUDENT'), { DB: db } as unknown as Env);
    const body = await response.json() as any;
    expect(response.status).toBe(403);
    expect(body.error?.code).toBe('ATTENDANCE_DISABLED');
    expect(db.records).toHaveLength(0);
  });

  it('does not permit a disabled or inactive student membership to check in', async () => {
    const db = new FakeAttendanceDb();
    db.setting.is_enabled = 1;
    db.memberships = db.memberships.filter(row => row.user_id !== 'student_1');
    const response = await handleStudentAttendanceCheckIn(attendanceUser('STUDENT'), { DB: db } as unknown as Env);
    expect(response.status).toBe(403);
    expect(db.records).toHaveLength(0);
  });
});

describe('Attendance authorization and roster', () => {
  it('allows an assigned teacher to read only their assigned class roster', async () => {
    const db = new FakeAttendanceDb();
    db.setting.is_enabled = 1;
    const today = getAttendanceDateKey(Date.now());
    db.records.push({
      id: 'attendance_1', group_id: db.group.id, student_id: 'student_1',
      attendance_date: today, status: 'PRESENT', checked_in_at: Date.now(),
      source: 'STUDENT_CHECK_IN', updated_by: 'student_1', updated_at: Date.now(),
    });
    const response = await handleGetAttendanceRoster(
      db.group.id, attendanceUser('TEACHER'),
      new Request('https://tanweer.test/api/v1/attendance/groups/class_10_A/roster'),
      { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.students).toHaveLength(1);
    expect(body.students[0].userId).toBe('student_1');
    expect(body.students[0].records.find((row: any) => row.date === today).status).toBe('PRESENT');
    expect(body.summary.presentCount).toBe(1);
  });

  it('rejects a teacher who has no active assignment to the requested class', async () => {
    const db = new FakeAttendanceDb();
    const response = await handleGetAttendanceRoster(
      db.group.id, attendanceUser('TEACHER', 'teacher_3'),
      new Request('https://tanweer.test/api/v1/attendance/groups/class_10_A/roster'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
    expect((await response.json() as any).error?.code).toBe('ATTENDANCE_GROUP_FORBIDDEN');
  });

  it('does not expose roster data to a student even if the student knows the group ID', async () => {
    const db = new FakeAttendanceDb();
    const response = await handleGetAttendanceRoster(
      db.group.id, attendanceUser('STUDENT'),
      new Request('https://tanweer.test/api/v1/attendance/groups/class_10_A/roster'),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
  });

  it('marks a previous unrecorded day absent only if attendance was enabled at its cutoff', async () => {
    const db = new FakeAttendanceDb();
    const today = getAttendanceDateKey(Date.now());
    const [year, month, day] = today.split('-').map(Number);
    const yesterday = new Date(Date.UTC(year, month - 1, day - 1)).toISOString().slice(0, 10);
    const yesterdayClose = getAttendanceDayWindow(yesterday).closesAt;
    db.setting.is_enabled = 1;
    db.settingEvents.push({
      id: 'setting_on', group_id: db.group.id, is_enabled: 1,
      changed_by: 'admin_1', changed_at: yesterdayClose - 10_000,
    });

    const url = 'https://tanweer.test/api/v1/attendance/groups/class_10_A/roster?from=' + yesterday + '&to=' + today;
    const enabledResponse = await handleGetAttendanceRoster(
      db.group.id, attendanceUser('ADMIN'), new Request(url), { DB: db } as unknown as Env
    );
    const enabledBody = await enabledResponse.json() as any;
    const yesterdayCell = enabledBody.students[0].records.find((row: any) => row.date === yesterday);
    expect(yesterdayCell.status).toBe('ABSENT');

    db.settingEvents = [{
      id: 'setting_off', group_id: db.group.id, is_enabled: 0,
      changed_by: 'admin_1', changed_at: yesterdayClose - 10_000,
    }];
    const disabledResponse = await handleGetAttendanceRoster(
      db.group.id, attendanceUser('ADMIN'), new Request(url), { DB: db } as unknown as Env
    );
    const disabledBody = await disabledResponse.json() as any;
    const disabledCell = disabledBody.students[0].records.find((row: any) => row.date === yesterday);
    expect(disabledCell.status).toBe('NOT_ENABLED');
  });
});

describe('Attendance administration and correction', () => {
  it('allows only the school admin to switch a class attendance setting and writes one event per change', async () => {
    const db = new FakeAttendanceDb();
    const denied = await handleUpdateAttendanceSetting(
      db.group.id, attendanceUser('TEACHER'),
      new Request('https://tanweer.test/settings', { method: 'PATCH', body: JSON.stringify({ enabled: true }) }),
      { DB: db } as unknown as Env
    );
    expect(denied.status).toBe(403);
    expect(db.setting.is_enabled).toBe(0);

    const request = () => new Request('https://tanweer.test/settings', {
      method: 'PATCH', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ enabled: true }),
    });
    const enabled = await handleUpdateAttendanceSetting(
      db.group.id, attendanceUser('ADMIN'), request(), { DB: db } as unknown as Env
    );
    expect(enabled.status).toBe(200);
    expect((await enabled.json() as any).enabled).toBe(true);
    expect(db.settingEvents).toHaveLength(1);
    expect(db.audit).toHaveLength(1);

    await handleUpdateAttendanceSetting(
      db.group.id, attendanceUser('ADMIN'), request(), { DB: db } as unknown as Env
    );
    expect(db.settingEvents).toHaveLength(1);
    expect(db.audit).toHaveLength(1);
  });

  it('allows an assigned teacher to correct a roster entry with a reason and audit trail', async () => {
    const db = new FakeAttendanceDb();
    const today = getAttendanceDateKey(Date.now());
    const request = new Request('https://tanweer.test/correction', {
      method: 'PATCH', headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ status: 'EXCUSED', reason: 'إثبات عذر قدمه الطالب للإدارة' }),
    });
    const response = await handleCorrectAttendanceRecord(
      db.group.id, 'student_1', today, attendanceUser('TEACHER'), request, { DB: db } as unknown as Env
    );
    const body = await response.json() as any;
    expect(response.status).toBe(200);
    expect(body.record.status).toBe('EXCUSED');
    expect(db.audit).toHaveLength(1);
  });

  it('does not allow anyone to mark today absent before the local midnight cutoff', async () => {
    const db = new FakeAttendanceDb();
    const today = getAttendanceDateKey(Date.now());
    const response = await handleCorrectAttendanceRecord(
      db.group.id,
      'student_1',
      today,
      attendanceUser('ADMIN'),
      new Request('https://tanweer.test/correction', {
        method: 'PATCH',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ status: 'ABSENT', reason: 'تسجيل غياب بعد انتهاء اليوم' }),
      }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(409);
    expect((await response.json() as any).error?.code).toBe('ATTENDANCE_CUTOFF_NOT_REACHED');
    expect(db.records).toHaveLength(0);
  });
  it('does not allow historical absence corrections on days when attendance was disabled', async () => {
    const db = new FakeAttendanceDb();
    const today = getAttendanceDateKey(Date.now());
    const [year, month, day] = today.split('-').map(Number);
    const yesterday = new Date(Date.UTC(year, month - 1, day - 1)).toISOString().slice(0, 10);
    const response = await handleCorrectAttendanceRecord(
      db.group.id,
      'student_1',
      yesterday,
      attendanceUser('ADMIN'),
      new Request('https://tanweer.test/correction', {
        method: 'PATCH',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ status: 'ABSENT', reason: 'تصحيح سجل غياب لليوم السابق' }),
      }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(409);
    expect((await response.json() as any).error?.code).toBe('ATTENDANCE_DISABLED_FOR_DATE');
    expect(db.records).toHaveLength(0);
  });
  it('allows historical absence correction when attendance was enabled through the end of that day', async () => {
    const db = new FakeAttendanceDb();
    const yesterday = addAttendanceDays(getAttendanceDateKey(Date.now()), -1);
    const cutoff = getAttendanceDayWindow(yesterday).closesAt;
    db.settingEvents.push({
      id: 'setting_enabled',
      group_id: db.group.id,
      is_enabled: 1,
      changed_by: 'admin_1',
      changed_at: cutoff - 60 * 60 * 1000,
    });

    const response = await handleCorrectAttendanceRecord(
      db.group.id,
      'student_1',
      yesterday,
      attendanceUser('ADMIN'),
      new Request('https://tanweer.test/correction', {
        method: 'PATCH',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ status: 'ABSENT', reason: 'لم يسجل الطالب حضوره في ذلك اليوم' }),
      }),
      { DB: db } as unknown as Env
    );

    expect(response.status).toBe(200);
    expect(db.records).toHaveLength(1);
    expect(db.records[0].status).toBe('ABSENT');
    expect(db.audit).toHaveLength(1);
  });
  it('rejects attendance correction from an unassigned teacher', async () => {
    const db = new FakeAttendanceDb();
    const response = await handleCorrectAttendanceRecord(
      db.group.id, 'student_1', getAttendanceDateKey(Date.now()),
      attendanceUser('TEACHER', 'teacher_3'),
      new Request('https://tanweer.test/correction', {
        method: 'PATCH', headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ status: 'ABSENT', reason: 'تصحيح غياب خاطئ' }),
      }),
      { DB: db } as unknown as Env
    );
    expect(response.status).toBe(403);
  });
});
