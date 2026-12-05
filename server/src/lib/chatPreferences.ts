export interface QuietHoursPreferences {
  enabled: boolean;
  startMinute: number;
  endMinute: number;
  timeZone: string;
}

export function isValidIanaTimeZone(value: unknown): value is string {
  if (typeof value !== 'string' || value.length < 1 || value.length > 64) return false;
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: value }).format(new Date(0));
    return true;
  } catch {
    return false;
  }
}

/** Uses the recipient's configured IANA zone, including DST transitions. */
export function isWithinQuietHours(timestamp: number, preferences: QuietHoursPreferences): boolean {
  if (!preferences.enabled) return false;
  if (!Number.isInteger(preferences.startMinute) || preferences.startMinute < 0 || preferences.startMinute > 1439) return false;
  if (!Number.isInteger(preferences.endMinute) || preferences.endMinute < 0 || preferences.endMinute > 1439) return false;
  if (preferences.startMinute === preferences.endMinute || !isValidIanaTimeZone(preferences.timeZone)) return false;
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: preferences.timeZone,
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(new Date(timestamp));
  const hour = Number(parts.find(part => part.type === 'hour')?.value);
  const minute = Number(parts.find(part => part.type === 'minute')?.value);
  if (!Number.isInteger(hour) || !Number.isInteger(minute)) return false;
  const currentMinute = hour * 60 + minute;
  if (preferences.startMinute < preferences.endMinute) {
    return currentMinute >= preferences.startMinute && currentMinute < preferences.endMinute;
  }
  return currentMinute >= preferences.startMinute || currentMinute < preferences.endMinute;
}
