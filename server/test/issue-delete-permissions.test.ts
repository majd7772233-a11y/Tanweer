import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import { Role } from '../src/lib/roles';
import { handleDeleteIssue } from '../src/services/issues';

type StoredIssue = { id: string; group_id: string; created_by: string };
type GroupMember = { group_id: string; user_id: string; role: string; status: string };

class IssueDeleteDb {
  issues: StoredIssue[] = [{ id: 'issue-a', group_id: 'group-a', created_by: 'student-owner' }];
  members: GroupMember[] = [
    { group_id: 'group-a', user_id: 'student-owner', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'group-a', user_id: 'student-other', role: 'STUDENT', status: 'ACTIVE' },
    { group_id: 'group-a', user_id: 'teacher-a', role: 'TEACHER', status: 'ACTIVE' },
  ];
  deletedIssueIds: string[] = [];
  deletedCommentIssueIds: string[] = [];

  prepare(sql: string) {
    const db = this;
    let params: unknown[] = [];
    const normalized = sql.trim().replace(/\s+/g, ' ');
    const statement = {
      bind(...values: unknown[]) {
        params = values;
        return statement;
      },
      async first<T = unknown>(): Promise<T | null> {
        if (normalized.startsWith('SELECT * FROM issues WHERE id = ?')) {
          return (db.issues.find((issue) => issue.id === params[0]) as T | undefined) ?? null;
        }
        if (normalized.startsWith('SELECT role, status FROM group_members')) {
          return (db.members.find((member) =>
            member.group_id === params[0] &&
            member.user_id === params[1] &&
            member.status === 'ACTIVE'
          ) as T | undefined) ?? null;
        }
        if (normalized.startsWith('SELECT role FROM group_members')) {
          return (db.members.find((member) =>
            member.group_id === params[0] &&
            member.user_id === params[1] &&
            member.status === 'ACTIVE'
          ) as T | undefined) ?? null;
        }
        return null;
      },
      async run(): Promise<{ success: boolean; meta: { changes: number } }> {
        if (normalized.startsWith('DELETE FROM issues WHERE id = ?')) {
          const id = String(params[0]);
          db.deletedIssueIds.push(id);
          db.issues = db.issues.filter((issue) => issue.id !== id);
          return { success: true, meta: { changes: 1 } };
        }
        if (normalized.startsWith('DELETE FROM issue_comments WHERE issue_id = ?')) {
          db.deletedCommentIssueIds.push(String(params[0]));
          return { success: true, meta: { changes: 1 } };
        }
        return { success: true, meta: { changes: 0 } };
      },
    };
    return statement;
  }
}

const owner: UserContext = {
  userId: 'student-owner', phoneNumber: '777000001', fullName: 'Owner',
  gradeId: 10, sectionId: 'A', role: Role.STUDENT,
};
const otherStudent: UserContext = {
  userId: 'student-other', phoneNumber: '777000002', fullName: 'Other',
  gradeId: 10, sectionId: 'A', role: Role.STUDENT,
};
const teacher: UserContext = {
  userId: 'teacher-a', phoneNumber: '777000003', fullName: 'Teacher',
  gradeId: 10, sectionId: 'A', role: Role.TEACHER,
};
const nonMember: UserContext = {
  userId: 'student-outside', phoneNumber: '777000004', fullName: 'Outside',
  gradeId: 10, sectionId: 'A', role: Role.STUDENT,
};
function env(db: IssueDeleteDb): Env { return { DB: db as any } as Env; }

describe('Issue deletion authorization', () => {
  it('allows the author to delete their own issue', async () => {
    const db = new IssueDeleteDb();
    const response = await handleDeleteIssue('issue-a', owner, env(db));
    expect(response.status).toBe(200);
    expect((await response.json() as any).success).toBe(true);
    expect(db.deletedIssueIds).toEqual(['issue-a']);
    expect(db.deletedCommentIssueIds).toEqual(['issue-a']);
  });

  it('rejects another student even when they are an active group member', async () => {
    const db = new IssueDeleteDb();
    const response = await handleDeleteIssue('issue-a', otherStudent, env(db));
    expect(response.status).toBe(403);
    expect((await response.json() as any).error.code).toBe('FORBIDDEN');
    expect(db.deletedIssueIds).toHaveLength(0);
    expect(db.issues).toHaveLength(1);
  });

  it('allows an assigned teacher with issue moderation permission to delete another member issue', async () => {
    const db = new IssueDeleteDb();
    const response = await handleDeleteIssue('issue-a', teacher, env(db));
    expect(response.status).toBe(200);
    expect(db.deletedIssueIds).toEqual(['issue-a']);
  });

  it('rejects deletion by a user who is not an active group member', async () => {
    const db = new IssueDeleteDb();
    const response = await handleDeleteIssue('issue-a', nonMember, env(db));
    expect(response.status).toBe(403);
    expect((await response.json() as any).error.code).toBe('FORBIDDEN_NOT_MEMBER');
    expect(db.deletedIssueIds).toHaveLength(0);
  });

  it('returns not found when the issue no longer exists', async () => {
    const db = new IssueDeleteDb();
    const response = await handleDeleteIssue('missing', owner, env(db));
    expect(response.status).toBe(404);
  });
});
