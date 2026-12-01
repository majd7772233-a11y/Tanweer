import { describe, expect, it } from 'vitest';
import { Env, UserContext } from '../src/env';
import { handleUpdateProfile } from '../src/services/users';

class ProfileUpdateDb {
  updates: unknown[][] = [];
  prepare(sql: string) {
    return {
      bind: (...params: unknown[]) => ({
        run: async () => {
          this.updates.push([sql, ...params]);
          return { meta: { changes: 1 } };
        },
      }),
    };
  }
}

const baseUser: UserContext = {
  userId: 'user_1',
  phoneNumber: '777000000',
  fullName: '??? ???????? ????????',
  gradeId: 10,
  sectionId: 'A',
  role: 'STUDENT',
  defaultGroupId: 'class_10_A',
};

async function call(role: string, body: Record<string, unknown>) {
  const db = new ProfileUpdateDb();
  const user = { ...baseUser, role } as UserContext;
  const request = new Request('https://tanweer.test/api/v1/me', {
    method: 'PATCH',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
  const response = await handleUpdateProfile(user, request, { DB: db } as unknown as Env);
  return { response, body: await response.json() as any, db };
}

describe('Legacy self-profile endpoint approval guard', () => {
  it.each(['STUDENT', 'MODERATOR', 'TEACHER', 'ADMIN'])(
    'never permits direct academic scope changes for %s',
    async role => {
      const { response, body, db } = await call(role, { gradeId: 11, sectionId: 'B' });
      expect(response.status).toBe(403);
      expect(body.error?.code || body.code).toBe('PROFILE_CHANGE_REQUEST_REQUIRED');
      expect(db.updates).toHaveLength(0);
    }
  );

  it.each(['STUDENT', 'MODERATOR'])(
    'requires %s name changes to use the approval workflow',
    async role => {
      const { response, body, db } = await call(role, { fullName: '??? ???? ????' });
      expect(response.status).toBe(403);
      expect(body.error?.code || body.code).toBe('PROFILE_CHANGE_REQUEST_REQUIRED');
      expect(db.updates).toHaveLength(0);
    }
  );

  it.each(['TEACHER', 'ADMIN'])(
    'allows %s to update ordinary personal name directly',
    async role => {
      const { response, body, db } = await call(role, { fullName: 'محمد علي حسن' });
      expect(response.status).toBe(200);
      expect(body.success).toBe(true);
      expect(body.user.fullName).toBe('محمد علي حسن');
      expect(db.updates).toHaveLength(1);
      expect(db.updates[0][0]).toContain('UPDATE users SET full_name');
    }
  );

  it('keeps the school administrator detached from class assignment', async () => {
    const { response, body } = await call('ADMIN', { gradeId: 10, sectionId: 'A' });
    expect(response.status).toBe(403);
    expect(body.error?.code || body.code).toBe('PROFILE_CHANGE_REQUEST_REQUIRED');
  });
});
