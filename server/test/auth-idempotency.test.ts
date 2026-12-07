import { describe, expect, it } from 'vitest';
import { Env } from '../src/env';
import { handleRegister } from '../src/services/auth';

const pepper = 'auth-idempotency-test-pepper';

interface IdempotencyRow {
  route: string;
  idempotency_key: string;
  request_hash: string;
  status: string;
  response_status: number | null;
  encrypted_response_payload: string | null;
  created_at: number;
  updated_at: number;
  expires_at: number;
}

function createInMemoryRegisterEnv() {
  const users = new Map<string, Record<string, unknown>>();
  const idempotency = new Map<string, IdempotencyRow>();
  const sessions = new Map<string, Record<string, unknown>>();
  let userCreateCalls = 0;

  const makeStatement = (sql: string, params: unknown[] = []) => ({
    sql,
    params,
    bind(...bound: unknown[]) {
      return makeStatement(sql, bound);
    },
    async first<T>() {
      if (sql.includes('FROM auth_idempotency_keys')) {
        const key = `${params[0]}::${params[1]}`;
        return (idempotency.get(key) as T | undefined) ?? null;
      }
      if (sql.includes('FROM users WHERE phone_number = ?')) {
        return (users.get(String(params[0])) as T | undefined) ?? null;
      }
      if (sql.includes('FROM sessions') && sql.includes('COUNT(DISTINCT device_id)')) {
        return { count: 0 } as T;
      }
      if (sql.includes('FROM system_settings')) {
        return { value: '2026-2027' } as T;
      }
      return null;
    },
    async run() {
      if (sql.includes('DELETE FROM auth_idempotency_keys') && sql.includes('WHERE expires_at <=')) {
        const now = Number(params[0]);
        let changes = 0;
        for (const [k, row] of idempotency.entries()) {
          if (row.expires_at <= now) {
            idempotency.delete(k);
            changes += 1;
          }
        }
        return { success: true, meta: { changes } };
      }
      if (sql.includes('DELETE FROM auth_idempotency_keys') && sql.includes('expires_at <=')) {
        const key = `${params[0]}::${params[1]}`;
        const now = Number(params[2]);
        const row = idempotency.get(key);
        if (row && row.expires_at <= now) {
          idempotency.delete(key);
          return { success: true, meta: { changes: 1 } };
        }
        return { success: true, meta: { changes: 0 } };
      }
      if (sql.includes('DELETE FROM auth_idempotency_keys') && sql.includes("status = 'PROCESSING'")) {
        const key = `${params[0]}::${params[1]}`;
        const row = idempotency.get(key);
        const matchesUpdated = params.length < 3 || row?.updated_at === Number(params[2]);
        if (row && row.status === 'PROCESSING' && matchesUpdated) {
          idempotency.delete(key);
          return { success: true, meta: { changes: 1 } };
        }
        return { success: true, meta: { changes: 0 } };
      }
      if (sql.includes('INSERT OR IGNORE INTO auth_idempotency_keys')) {
        const key = `${params[0]}::${params[1]}`;
        if (idempotency.has(key)) {
          return { success: true, meta: { changes: 0 } };
        }
        idempotency.set(key, {
          route: String(params[0]),
          idempotency_key: String(params[1]),
          request_hash: String(params[2]),
          status: 'PROCESSING',
          response_status: null,
          encrypted_response_payload: null,
          created_at: Number(params[3]),
          updated_at: Number(params[4]),
          expires_at: Number(params[5]),
        });
        return { success: true, meta: { changes: 1 } };
      }
      if (sql.includes('UPDATE auth_idempotency_keys') && sql.includes("status = 'COMPLETED'")) {
        const key = `${params[3]}::${params[4]}`;
        const row = idempotency.get(key);
        if (!row || row.status !== 'PROCESSING') {
          return { success: true, meta: { changes: 0 } };
        }
        row.status = 'COMPLETED';
        row.response_status = 200;
        row.encrypted_response_payload = String(params[0]);
        row.updated_at = Number(params[1]);
        row.expires_at = Number(params[2]);
        return { success: true, meta: { changes: 1 } };
      }
      if (sql.includes('UPDATE auth_idempotency_keys') && sql.includes('SET updated_at = ?, expires_at = ?')) {
        const key = `${params[2]}::${params[3]}`;
        const row = idempotency.get(key);
        if (!row || row.status !== 'PROCESSING' || row.updated_at !== Number(params[4]) || row.request_hash !== String(params[5])) {
          return { success: true, meta: { changes: 0 } };
        }
        row.updated_at = Number(params[0]);
        row.expires_at = Number(params[1]);
        return { success: true, meta: { changes: 1 } };
      }
      if (sql.includes('INSERT INTO users')) {
        const phone = String(params[1]);
        if (users.has(phone)) {
          throw new Error('UNIQUE constraint failed: users.phone_number');
        }
        userCreateCalls += 1;
        users.set(phone, {
          id: params[0],
          phone_number: phone,
          grade_id: params[4],
          section_id: params[5],
          status: 'ACTIVE',
        });
        return { success: true, meta: { changes: 1 } };
      }
      if (sql.includes('INSERT INTO sessions')) {
        sessions.set(`${params[1]}::${params[2]}`, { id: params[0] });
        return { success: true, meta: { changes: 1 } };
      }
      return { success: true, meta: { changes: 1 } };
    },
  });

  const env = {
    SESSION_PEPPER: pepper,
    PASSWORD_PEPPER: pepper,
    DB: {
      prepare(sql: string) {
        return makeStatement(sql);
      },
      async batch(statements: Array<ReturnType<typeof makeStatement>>) {
        const results = [];
        for (const stmt of statements) {
          results.push(await stmt.run());
        }
        return results;
      },
    },
  } as unknown as Env;

  return {
    env,
    idempotency,
    users,
    getUserCreateCalls: () => userCreateCalls,
  };
}

const validPayload = {
  fullName: 'أحمد محمد علي',
  phoneNumber: '+967771234567',
  password: 'StrongPassword@123',
  gradeId: 11,
  sectionId: 'B',
  deviceId: 'device_id_12345678',
};

describe('POST /api/v1/auth/register Idempotency-Key support', () => {
  it('replays original user, token, and recoveryCode on retry with the same Idempotency-Key instead of 409 PHONE_EXISTS', async () => {
    const store = createInMemoryRegisterEnv();
    const idempotencyKey = 'reg_retry_key_0001';

    const firstRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(firstRes.status).toBe(200);
    const firstJson = await firstRes.json() as Record<string, unknown>;
    expect(firstJson.success).toBe(true);
    expect(typeof firstJson.token).toBe('string');
    expect(typeof firstJson.recoveryCode).toBe('string');

    // Verify encrypted payload stored in DB does not leak raw password or plaintext token/recoveryCode
    const storedRow = store.idempotency.get(`POST /api/v1/auth/register::${idempotencyKey}`);
    expect(storedRow?.status).toBe('COMPLETED');
    expect(storedRow?.encrypted_response_payload).toBeTruthy();
    expect(storedRow?.encrypted_response_payload).not.toContain(String(firstJson.token));
    expect(storedRow?.encrypted_response_payload).not.toContain(String(firstJson.recoveryCode));
    expect(storedRow?.encrypted_response_payload).not.toContain(validPayload.password);

    // Retry simulating a dropped response on the client
    const secondRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(secondRes.status).toBe(200);
    const secondJson = await secondRes.json() as Record<string, unknown>;
    expect(secondJson).toEqual(firstJson);
    expect(store.getUserCreateCalls()).toBe(1);
  });

  it('rejects reusing the same Idempotency-Key with different registration details', async () => {
    const store = createInMemoryRegisterEnv();
    const idempotencyKey = 'reg_conflict_key_0002';

    const firstRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(firstRes.status).toBe(200);

    const conflictRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify({
          ...validPayload,
          phoneNumber: '+967779876543',
        }),
      }),
      store.env
    );
    expect(conflictRes.status).toBe(409);
    const conflictJson = await conflictRes.json() as { success: boolean; error: { code: string } };
    expect(conflictJson.success).toBe(false);
    expect(conflictJson.error.code).toBe('IDEMPOTENCY_KEY_CONFLICT');
  });

  it('returns REGISTRATION_IN_PROGRESS when a matching Idempotency-Key is still processing', async () => {
    const store = createInMemoryRegisterEnv();
    const idempotencyKey = 'reg_in_progress_0003';

    // Simulate in-flight request row created concurrently before completion
    store.idempotency.set(`POST /api/v1/auth/register::${idempotencyKey}`, {
      route: 'POST /api/v1/auth/register',
      idempotency_key: idempotencyKey,
      request_hash: 'different-or-matching-checked-after-reserve',
      status: 'PROCESSING',
      response_status: null,
      encrypted_response_payload: null,
      created_at: Date.now(),
      updated_at: Date.now(),
      expires_at: Date.now() + 60_000,
    });

    // Align stored request_hash with real compute by running once? Better: test invalid key rejection + real in-flight via first request hook:
    const res = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    // Because stored request_hash differed from payload hash, fail closed as conflict rather than executing duplicate creation
    expect(res.status).toBe(409);
    const body = await res.json() as { error: { code: string } };
    expect(body.error.code).toBe('IDEMPOTENCY_KEY_CONFLICT');

    // Now simulate matching hash while still PROCESSING
    store.idempotency.clear();
    const firstValidRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(firstValidRes.status).toBe(200);
    const completedRow = store.idempotency.get(`POST /api/v1/auth/register::${idempotencyKey}`)!;
    completedRow.status = 'PROCESSING';
    completedRow.encrypted_response_payload = null;

    const inProgressRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(inProgressRes.status).toBe(409);
    const inProgressJson = await inProgressRes.json() as { error: { code: string } };
    expect(inProgressJson.error.code).toBe('REGISTRATION_IN_PROGRESS');
  });

  it('releases the PROCESSING key if registration fails due to existing phone so the key does not get stuck', async () => {
    const store = createInMemoryRegisterEnv();
    store.users.set('+967771234567', {
      id: 'existing-user',
      phone_number: '+967771234567',
      grade_id: 11,
      section_id: 'B',
      status: 'ACTIVE',
    });

    const idempotencyKey = 'reg_existing_phone_0004';
    const res = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );

    expect(res.status).toBe(409);
    const json = await res.json() as { error: { code: string } };
    expect(json.error.code).toBe('PHONE_EXISTS');
    expect(store.idempotency.has(`POST /api/v1/auth/register::${idempotencyKey}`)).toBe(false);
  });

  it('remains backward-compatible when Idempotency-Key header is omitted', async () => {
    const store = createInMemoryRegisterEnv();
    const res = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(res.status).toBe(200);
    const json = await res.json() as Record<string, unknown>;
    expect(json.success).toBe(true);
    expect(store.idempotency.size).toBe(0);
  });

  it('rejects malformed Idempotency-Key headers cleanly with 400', async () => {
    const store = createInMemoryRegisterEnv();
    const res = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': 'bad key!',
        },
        body: JSON.stringify(validPayload),
      }),
      store.env
    );
    expect(res.status).toBe(400);
    const json = await res.json() as { error: { code: string } };
    expect(json.error.code).toBe('INVALID_IDEMPOTENCY_KEY');
  });
});
