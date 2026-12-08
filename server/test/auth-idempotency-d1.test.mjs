import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { handleRegister } from '../src/services/auth';

const pepper = 'auth-idempotency-d1-real-sqlite-pepper';

function createRealSqliteD1Env() {
  const sqlite = new DatabaseSync(':memory:');
  sqlite.exec('PRAGMA foreign_keys = OFF;');

  const here = path.dirname(fileURLToPath(import.meta.url));
  const migrationsDir = path.resolve(here, '../src/db/migrations');
  const migrationFiles = fs.readdirSync(migrationsDir)
    .filter((f) => f.endsWith('.sql'))
    .sort();

  for (const file of migrationFiles) {
    const sql = fs.readFileSync(path.join(migrationsDir, file), 'utf8');
    sqlite.exec(sql);
  }

  const wrapStatement = (sql, params = []) => {
    const stmtObj = {
      bind(...bound) {
        return wrapStatement(sql, bound);
      },
      async first() {
        const stmt = sqlite.prepare(sql);
        const row = stmt.get(...params);
        return row ?? null;
      },
      async all() {
        const stmt = sqlite.prepare(sql);
        const results = stmt.all(...params);
        return { success: true, results };
      },
      async run() {
        const stmt = sqlite.prepare(sql);
        const info = stmt.run(...params);
        return { success: true, meta: { changes: Number(info.changes ?? 0) } };
      },
      _executeSync() {
        const stmt = sqlite.prepare(sql);
        const info = stmt.run(...params);
        return { success: true, meta: { changes: Number(info.changes ?? 0) } };
      },
    };
    return stmtObj;
  };

  const env = {
    SESSION_PEPPER: pepper,
    PASSWORD_PEPPER: pepper,
    DB: {
      prepare(sql) {
        return wrapStatement(sql);
      },
      async batch(statements) {
        sqlite.exec('BEGIN IMMEDIATE');
        try {
          const results = statements.map((s) => s._executeSync());
          sqlite.exec('COMMIT');
          return results;
        } catch (err) {
          sqlite.exec('ROLLBACK');
          throw err;
        }
      },
    },
  };

  return { sqlite, env };
}

const samplePayload = {
  fullName: 'أحمد محمد علي',
  phoneNumber: '+967771234567',
  password: 'StrongPassword@123',
  gradeId: 11,
  sectionId: 'B',
  deviceId: 'device_sqlite_test_01',
};

describe('POST /api/v1/auth/register real SQLite D1 transactions & lease recovery', () => {
  it('recovers a crashed Worker PROCESSING record once its lease expires without duplicating users', async () => {
    const { sqlite, env } = createRealSqliteD1Env();
    const idempotencyKey = 'reg_crashed_worker_key_01';

    // Run a valid registration first only to capture the exact server request_hash for the crashed lease test
    const probeKey = 'reg_probe_hash_key_00';
    const probeRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': probeKey },
        body: JSON.stringify({ ...samplePayload, phoneNumber: '+967771111111' }),
      }),
      env
    );
    expect(probeRes.status).toBe(200);

    // Now test a clean phone with a simulated crashed PROCESSING row whose lease expired 60s ago
    // First reserve with a fresh request, verify active lease blocks, then backdate updated_at/expires_at to simulate crash.
    const seedRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify(samplePayload),
      }),
      env
    );
    expect(seedRes.status).toBe(200);
    const createdPhoneRow = sqlite.prepare('SELECT id FROM users WHERE phone_number = ?').get('+967771234567');
    expect(createdPhoneRow).toBeTruthy();

    // Now simulate an interrupted registration on another phone where Worker crashed before D1 batch ran:
    const crashedPhone = '+967772222222';
    const crashedKey = 'reg_crashed_lease_key_02';
    const stalePayload = { ...samplePayload, phoneNumber: crashedPhone };

    // Create a completed row to steal its exact request_hash, then delete the user + set PROCESSING with stale timestamp
    const tempRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crashedKey },
        body: JSON.stringify(stalePayload),
      }),
      env
    );
    expect(tempRes.status).toBe(200);
    const savedRow = sqlite
      .prepare('SELECT request_hash FROM auth_idempotency_keys WHERE idempotency_key = ?')
      .get(crashedKey);

    sqlite.prepare('DELETE FROM users WHERE phone_number = ?').run(crashedPhone);
    const twoMinutesAgo = Date.now() - 120_000;
    sqlite
      .prepare(
        `UPDATE auth_idempotency_keys
         SET status = 'PROCESSING', response_status = NULL, encrypted_response_payload = NULL,
             updated_at = ?, expires_at = ?
         WHERE idempotency_key = ?`
      )
      .run(twoMinutesAgo, twoMinutesAgo + 45_000, crashedKey);

    // Retry should reclaim the expired PROCESSING lease and complete account creation cleanly!
    const recoveredRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crashedKey },
        body: JSON.stringify(stalePayload),
      }),
      env
    );
    expect(recoveredRes.status).toBe(200);
    const recoveredJson = await recoveredRes.json();
    expect(recoveredJson.success).toBe(true);
    expect(typeof recoveredJson.recoveryCode).toBe('string');

    const finalKeyRow = sqlite
      .prepare('SELECT status, request_hash FROM auth_idempotency_keys WHERE idempotency_key = ?')
      .get(crashedKey);
    expect(finalKeyRow.status).toBe('COMPLETED');
    expect(finalKeyRow.request_hash).toBe(savedRow.request_hash);
    sqlite.close();
  }, 15000)

  it('rejects stealing an active PROCESSING lease within 45s', async () => {
    const { sqlite, env } = createRealSqliteD1Env();
    const activeKey = 'reg_active_lease_key_03';
    const activePayload = { ...samplePayload, phoneNumber: '+967773333333' };

    const seedRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': activeKey },
        body: JSON.stringify(activePayload),
      }),
      env
    );
    expect(seedRes.status).toBe(200);

    // Set row back to active PROCESSING (updated 2 seconds ago, expires in 43s)
    const now = Date.now();
    sqlite
      .prepare(
        `UPDATE auth_idempotency_keys
         SET status = 'PROCESSING', response_status = NULL, encrypted_response_payload = NULL,
             updated_at = ?, expires_at = ?
         WHERE idempotency_key = ?`
      )
      .run(now - 2_000, now + 43_000, activeKey);

    const concurrentRes = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': activeKey },
        body: JSON.stringify(activePayload),
      }),
      env
    );
    expect(concurrentRes.status).toBe(409);
    const body = await concurrentRes.json();
    expect(body.error.code).toBe('REGISTRATION_IN_PROGRESS');
    sqlite.close();
  }, 15000)

  it('handles concurrent registration bursts in real SQLite without duplicate users or corrupted state', async () => {
    const { sqlite, env } = createRealSqliteD1Env();
    const burstKey = 'reg_concurrent_burst_04';
    const burstPayload = { ...samplePayload, phoneNumber: '+967774444444' };

    const req = () =>
      handleRegister(
        new Request('https://tanweer.test/api/v1/auth/register', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Idempotency-Key': burstKey },
          body: JSON.stringify(burstPayload),
        }),
        env
      );

    const responses = await Promise.all([req(), req(), req()]);
    const statuses = responses.map((r) => r.status);
    const bodies = await Promise.all(responses.map((r) => r.json()));

    // At least one 200, remaining are either replayed 200 or 409 REGISTRATION_IN_PROGRESS; never 500 or PHONE_EXISTS
    expect(statuses.some((s) => s === 200)).toBe(true);
    for (let i = 0; i < responses.length; i++) {
      if (statuses[i] === 409) {
        expect(bodies[i].error.code).toBe('REGISTRATION_IN_PROGRESS');
      } else {
        expect(statuses[i]).toBe(200);
        expect(bodies[i].success).toBe(true);
      }
    }

    const userCount = sqlite
      .prepare('SELECT COUNT(*) as c FROM users WHERE phone_number = ?')
      .get('+967774444444');
    expect(userCount.c).toBe(1);
    sqlite.close();
  });

  it('purges expired idempotency rows automatically on subsequent idempotent registrations', async () => {
    const { sqlite, env } = createRealSqliteD1Env();
    const past = Date.now() - 10_000;
    sqlite
      .prepare(
        `INSERT INTO auth_idempotency_keys
         (route, idempotency_key, request_hash, status, response_status, encrypted_response_payload, created_at, updated_at, expires_at)
         VALUES ('POST /api/v1/auth/register', 'expired_key_cleanup_05', 'hash123', 'COMPLETED', 200, 'cipher', ?, ?, ?)`
      )
      .run(past - 100_000, past - 100_000, past);

    const res = await handleRegister(
      new Request('https://tanweer.test/api/v1/auth/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'fresh_key_06' },
        body: JSON.stringify({ ...samplePayload, phoneNumber: '+967775555555' }),
      }),
      env
    );
    expect(res.status).toBe(200);

    const remainingExpired = sqlite
      .prepare('SELECT COUNT(*) as c FROM auth_idempotency_keys WHERE idempotency_key = ?')
      .get('expired_key_cleanup_05');
    expect(remainingExpired.c).toBe(0);
    sqlite.close();
  });
});
