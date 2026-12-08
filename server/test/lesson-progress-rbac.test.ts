import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import { handleGetMyContentProgress, handleRecordStudentContentProgress } from '../src/services/lessonProgress';

function roleDb(role: string) {
  return {
    prepare: (_sql: string) => {
      const statement = {
        bind: (..._values: unknown[]) => statement,
        first: async () => ({ role, status: 'ACTIVE' }),
      };
      return statement;
    },
  };
}

function user(role: string): UserContext {
  return { userId: 'role-check-user', phoneNumber: '', fullName: 'Role Check', gradeId: 10, sectionId: 'A', role };
}

describe('lesson progress student-only role guard', () => {
  it('rejects teachers and administrators from recording individual student progress before reading content', async () => {
    for (const role of ['TEACHER', 'VERIFIED_TEACHER', 'MODERATOR', 'ADMIN', 'SYSTEM_OWNER']) {
      const response = await handleRecordStudentContentProgress(
        'content_1', user(role), new Request('https://example.test', { method: 'POST', body: '{}' }),
        { DB: roleDb(role) as any } as Env
      );
      expect(response.status).toBe(403);
      expect(await response.text()).toContain('FORBIDDEN_STUDENT_ONLY');
    }
  });

  it('rejects non-students from reading student progress', async () => {
    for (const role of ['TEACHER', 'MODERATOR', 'ADMIN']) {
      const response = await handleGetMyContentProgress('class_10_A', user(role), { DB: roleDb(role) as any } as Env);
      expect(response.status).toBe(403);
      expect(await response.text()).toContain('FORBIDDEN_STUDENT_ONLY');
    }
  });
});
