import { describe, expect, it } from 'vitest';
import { handleGetChatSettings, handleUpdateChatSettings } from '../src/services/chat';
import { isWithinQuietHours } from '../src/lib/chatPreferences';
import type { Env, UserContext } from '../src/env';

const user: UserContext = {
  userId: 'quiet-user', phoneNumber: '100', fullName: 'Quiet User',
  gradeId: 10, sectionId: 'A', role: 'MEMBER',
};

type Captured = { sql: string; params: unknown[] };
class SettingsStatement {
  private params: unknown[] = [];
  constructor(private readonly sql: string, private readonly state: { settings: any; runs: Captured[] }) {}
  bind(...params: unknown[]) { this.params = params; return this; }
  async first<T>() {
    this.state.runs.push({ sql: this.sql, params: this.params });
    return this.state.settings as T | null;
  }
  async run() {
    this.state.runs.push({ sql: this.sql, params: this.params });
    return { success: true, meta: { changes: 1 } };
  }
}
class SettingsDatabase {
  readonly state = { settings: null as any, runs: [] as Captured[] };
  prepare(sql: string) { return new SettingsStatement(sql, this.state); }
}
function environment(): Env {
  return { DB: new SettingsDatabase() as unknown as D1Database, CHAT: {} as DurableObjectNamespace };
}
function patch(body: unknown): Request {
  return new Request('https://tanweer.test/api/v1/chat/settings', {
    method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
}

describe('chat quiet-hours preferences', () => {
  it('returns safe defaults when the account has not saved chat settings', async () => {
    const response = await handleGetChatSettings(user, environment());
    expect(response.status).toBe(200);
    await expect(response.json()).resolves.toMatchObject({
      success: true, settingsConfigured: false,
      readReceiptsEnabled: true, notificationsEnabled: true,
      quietHoursEnabled: false, quietHoursStartMinute: 1320, quietHoursEndMinute: 420,
      timeZone: 'UTC',
    });
  });

  it('stores quiet hours, time bounds and IANA zone without resetting existing preferences', async () => {
    const env = environment();
    const response = await handleUpdateChatSettings(user, patch({
      quietHoursEnabled: true, quietHoursStartMinute: 1320,
      quietHoursEndMinute: 420, timeZone: 'Asia/Aden',
    }), env);
    expect(response.status).toBe(200);
    const write = (env.DB as unknown as SettingsDatabase).state.runs.find(item => item.sql.includes('INSERT INTO chat_user_settings'));
    expect(write).toBeTruthy();
    expect(write?.sql).toContain('COALESCE(?, chat_user_settings.notifications_enabled)');
    expect(write?.params).toEqual(expect.arrayContaining([1, 1320, 420, 'Asia/Aden']));
  });

  it('preserves quiet-hours values when only read receipts are patched', async () => {
    const env = environment();
    const response = await handleUpdateChatSettings(user, patch({ readReceiptsEnabled: false }), env);
    expect(response.status).toBe(200);
    const write = (env.DB as unknown as SettingsDatabase).state.runs.find(item => item.sql.includes('INSERT INTO chat_user_settings'));
    expect(write).toBeTruthy();
    expect(write?.params[3]).toBeNull();
    expect(write?.params[4]).toBeNull();
    expect(write?.params[5]).toBeNull();
    expect(write?.params[6]).toBeNull();
  });

  it('rejects invalid zones and zero-length windows before changing preferences', async () => {
    const env = environment();
    const invalidZone = await handleUpdateChatSettings(user, patch({
      quietHoursEnabled: true, quietHoursStartMinute: 1320,
      quietHoursEndMinute: 420, timeZone: 'Mars/Olympus',
    }), env);
    const emptyWindow = await handleUpdateChatSettings(user, patch({
      quietHoursEnabled: true, quietHoursStartMinute: 500,
      quietHoursEndMinute: 500, timeZone: 'UTC',
    }), env);
    expect(invalidZone.status).toBe(422);
    expect(emptyWindow.status).toBe(422);
    expect((env.DB as unknown as SettingsDatabase).state.runs.filter(item => item.sql.includes('INSERT INTO chat_user_settings'))).toHaveLength(0);
  });

  it('handles overnight boundaries exactly in UTC', () => {
    const prefs = { enabled: true, startMinute: 1320, endMinute: 420, timeZone: 'UTC' };
    expect(isWithinQuietHours(Date.parse('2026-12-03T22:00:00Z'), prefs)).toBe(true);
    expect(isWithinQuietHours(Date.parse('2026-12-04T06:59:00Z'), prefs)).toBe(true);
    expect(isWithinQuietHours(Date.parse('2026-12-04T07:00:00Z'), prefs)).toBe(false);
    expect(isWithinQuietHours(Date.parse('2026-12-03T12:00:00Z'), prefs)).toBe(false);
  });

  it('evaluates the quiet window in the recipient zone, not the Worker UTC clock', () => {
    const prefs = { enabled: true, startMinute: 1320, endMinute: 420, timeZone: 'Asia/Aden' };
    expect(isWithinQuietHours(Date.parse('2026-12-03T19:00:00Z'), prefs)).toBe(true);
  });
});
