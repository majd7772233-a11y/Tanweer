import { describe, expect, it } from 'vitest';
import { handleDeleteHomework, handleUpdateHomework } from '../src/services/homework';
import { Env, UserContext } from '../src/env';

type HomeworkRow = {
  id: string;
  group_id: string;
  subject_id: string;
  created_by: string;
  due_date: string;
  title: string;
  details: string | null;
  page_numbers: string | null;
  question_numbers: string | null;
  media_urls: string | null;
  is_official: number;
};

class HomeworkOwnershipDb {
  constructor(
    private readonly users: Record<string, { role: string; status: string }> = {
      teacher_assigned: { role: 'TEACHER', status: 'ACTIVE' },
      teacher_unassigned: { role: 'TEACHER', status: 'ACTIVE' },
      student_owner_1: { role: 'STUDENT', status: 'ACTIVE' },
      student_other_2: { role: 'STUDENT', status: 'ACTIVE' },
      mod_1: { role: 'MODERATOR', status: 'ACTIVE' },
      admin_1: { role: 'ADMIN', status: 'ACTIVE' },
    },
    private readonly memberStatus: Record<string, string> = {
      teacher_assigned: 'ACTIVE',
      teacher_unassigned: 'ACTIVE',
      student_owner_1: 'ACTIVE',
      student_other_2: 'ACTIVE',
      mod_1: 'ACTIVE',
      admin_1: 'ACTIVE',
    },
    private readonly assignments: Array<{ teacher_id: string; group_id: string; subject_id: string }> = [
      { teacher_id: 'teacher_assigned', group_id: 'class_10_A', subject_id: 'math' },
    ]
  ) {}

  row: HomeworkRow = {
    id: 'hw_owner_1',
    group_id: 'class_10_A',
    subject_id: 'math',
    created_by: 'student_owner_1',
    due_date: '2026-11-25',
    title: 'Original homework',
    details: 'Read the chapter',
    page_numbers: '12-14',
    question_numbers: '1-5',
    media_urls: null,
    is_official: 1,
  };

  updateCalls = 0;
  homeworkDeleteCalls = 0;
  completionDeleteCalls = 0;
  mediaDeleteCalls = 0;
  auditLogs = 0;

  prepare(sql: string) {
    const normalized = sql.replace(/\s+/g, ' ').trim().toUpperCase();
    let values: unknown[] = [];
    const statement = {
      bind: (...bound: unknown[]) => {
        values = bound;
        return statement;
      },
      first: async () => {
        if (normalized.includes('FROM USERS WHERE ID = ?')) {
          const userId = String(values[0]);
          return this.users[userId] || null;
        }
        if (normalized.includes('FROM GROUP_MEMBERS')) {
          const userId = String(values[1]);
          const status = this.memberStatus[userId];
          return status === 'ACTIVE' ? { role: this.users[userId]?.role || 'STUDENT', status } : null;
        }
        if (normalized.includes('FROM TEACHER_ASSIGNMENTS')) {
          const [teacherId, groupId, subjectId, canonSub] = values;
          const match = this.assignments.find(
            a =>
              a.teacher_id === teacherId &&
              a.group_id === groupId &&
              (a.subject_id === subjectId || a.subject_id.toLowerCase() === canonSub)
          );
          return match ? { id: 'ta_1' } : null;
        }
        if (normalized.startsWith('SELECT * FROM HOMEWORKS')) {
          return { ...this.row };
        }
        return null;
      },
      all: async () => ({ results: [] }),
      run: async () => {
        if (normalized.startsWith('INSERT INTO ROLE_AUDIT_LOG')) {
          this.auditLogs++;
        } else if (normalized.startsWith('UPDATE HOMEWORKS')) {
          this.updateCalls++;
          const [title, detailsProvided, details, dueDate, pagesProvided, pages, questionsProvided, questions, official, id] =
            values as [string | null, number, string | null, string | null, number, string | null, number, string | null, number | null, string];
          if (id === this.row.id) {
            if (title !== null) this.row.title = title;
            if (detailsProvided === 1) this.row.details = details || null;
            if (dueDate !== null) this.row.due_date = dueDate;
            if (pagesProvided === 1) this.row.page_numbers = pages || null;
            if (questionsProvided === 1) this.row.question_numbers = questions || null;
            if (official !== null) this.row.is_official = official;
          }
        } else if (normalized.startsWith('DELETE FROM HOMEWORKS')) {
          this.homeworkDeleteCalls++;
        } else if (normalized.startsWith('DELETE FROM HOMEWORK_COMPLETIONS')) {
          this.completionDeleteCalls++;
        } else if (normalized.startsWith('DELETE FROM HOMEWORK_MEDIA')) {
          this.mediaDeleteCalls++;
        }
        return { success: true, meta: { changes: 1 } };
      },
    };
    return statement;
  }
}

function makeEnv(db: HomeworkOwnershipDb): Env {
  return { DB: db as any } as Env;
}

const assignedTeacher: UserContext = {
  userId: 'teacher_assigned',
  phoneNumber: '700000010',
  fullName: 'Assigned Teacher',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};

const unassignedTeacher: UserContext = {
  userId: 'teacher_unassigned',
  phoneNumber: '700000011',
  fullName: 'Unassigned Teacher',
  gradeId: 10,
  sectionId: 'A',
  role: 'TEACHER',
};

const legacyStudentCreator: UserContext = {
  userId: 'student_owner_1',
  phoneNumber: '700000001',
  fullName: 'Student Owner',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
};

const moderatorUser: UserContext = {
  userId: 'mod_1',
  phoneNumber: '700000003',
  fullName: 'Group Moderator',
  gradeId: 10,
  sectionId: 'A',
  role: 'MODERATOR',
};

const adminUser: UserContext = {
  userId: 'admin_1',
  phoneNumber: '700000004',
  fullName: 'School Admin',
  gradeId: 10,
  sectionId: 'A',
  role: 'ADMIN',
};

describe('Strict teacher-only homework ownership & scope enforcement', () => {
  it('allows the live assigned teacher to update and explicitly clear optional fields', async () => {
    const db = new HomeworkOwnershipDb();
    const request = new Request('https://example.test/api/homeworks/hw_owner_1', {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        title: 'Updated homework',
        dueDate: '2026-12-01',
        details: '',
        pageNumbers: '',
      }),
    });

    const response = await handleUpdateHomework('hw_owner_1', assignedTeacher, request, makeEnv(db));

    expect(response.status).toBe(200);
    expect(db.updateCalls).toBe(1);
    expect(db.row.title).toBe('Updated homework');
    expect(db.row.due_date).toBe('2026-12-01');
    expect(db.row.details).toBeNull();
    expect(db.row.page_numbers).toBeNull();
    expect(db.row.question_numbers).toBe('1-5');
  });

  it('preserves optional values when the patch omits them', async () => {
    const db = new HomeworkOwnershipDb();
    const request = new Request('https://example.test/api/homeworks/hw_owner_1', {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: 'Title only' }),
    });

    const response = await handleUpdateHomework('hw_owner_1', assignedTeacher, request, makeEnv(db));

    expect(response.status).toBe(200);
    expect(db.row.title).toBe('Title only');
    expect(db.row.details).toBe('Read the chapter');
    expect(db.row.page_numbers).toBe('12-14');
    expect(db.row.question_numbers).toBe('1-5');
  });

  it('rejects students (even legacy created_by) and moderators from editing homework (403)', async () => {
    const db = new HomeworkOwnershipDb();
    const req = () =>
      new Request('https://example.test/api/homeworks/hw_owner_1', {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ title: 'Unauthorized title' }),
      });

    const studentRes = await handleUpdateHomework('hw_owner_1', legacyStudentCreator, req(), makeEnv(db));
    const modRes = await handleUpdateHomework('hw_owner_1', moderatorUser, req(), makeEnv(db));
    const unassignedRes = await handleUpdateHomework('hw_owner_1', unassignedTeacher, req(), makeEnv(db));

    expect(studentRes.status).toBe(403);
    expect(modRes.status).toBe(403);
    expect(unassignedRes.status).toBe(403);
    expect(db.updateCalls).toBe(0);
    expect(db.row.title).toBe('Original homework');
  });

  it('rejects a blank required title without writing', async () => {
    const db = new HomeworkOwnershipDb();
    const request = new Request('https://example.test/api/homeworks/hw_owner_1', {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: '   ' }),
    });

    const response = await handleUpdateHomework('hw_owner_1', assignedTeacher, request, makeEnv(db));

    expect(response.status).toBe(400);
    expect(db.updateCalls).toBe(0);
    expect(db.row.title).toBe('Original homework');
  });

  it('allows the live assigned teacher to delete homework and associated records', async () => {
    const db = new HomeworkOwnershipDb();

    const response = await handleDeleteHomework('hw_owner_1', assignedTeacher, makeEnv(db));

    expect(response.status).toBe(200);
    expect(db.homeworkDeleteCalls).toBe(1);
    expect(db.completionDeleteCalls).toBe(1);
    expect(db.mediaDeleteCalls).toBe(1);
  });

  it('rejects students, moderators, and unassigned teachers from deleting homework (403)', async () => {
    const db = new HomeworkOwnershipDb();

    const studentRes = await handleDeleteHomework('hw_owner_1', legacyStudentCreator, makeEnv(db));
    const modRes = await handleDeleteHomework('hw_owner_1', moderatorUser, makeEnv(db));
    const unassignedRes = await handleDeleteHomework('hw_owner_1', unassignedTeacher, makeEnv(db));

    expect(studentRes.status).toBe(403);
    expect(modRes.status).toBe(403);
    expect(unassignedRes.status).toBe(403);
    expect(db.homeworkDeleteCalls).toBe(0);
    expect(db.completionDeleteCalls).toBe(0);
    expect(db.mediaDeleteCalls).toBe(0);
  });

  it('logs an audit entry when an admin deletes homework via exceptional override', async () => {
    const db = new HomeworkOwnershipDb();

    const response = await handleDeleteHomework('hw_owner_1', adminUser, makeEnv(db));

    expect(response.status).toBe(200);
    expect(db.homeworkDeleteCalls).toBe(1);
    expect(db.auditLogs).toBe(1);
  });
});
