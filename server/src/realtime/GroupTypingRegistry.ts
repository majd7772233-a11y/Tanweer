export const GROUP_TYPING_TTL_MS = 6_500;
export const GROUP_TYPING_MIN_INTERVAL_MS = 2_200;

export interface GroupTypingAudience {
  groupId: string;
  userId: string;
}

export function shouldDeliverGroupTypingEvent(
  recipient: GroupTypingAudience,
  sender: GroupTypingAudience
): boolean {
  return recipient.groupId === sender.groupId && recipient.userId !== sender.userId;
}
export interface GroupTypingIdentity {
  groupId: string;
  userId: string;
  fullName: string;
}

interface GroupTypingEntry extends GroupTypingIdentity {
  expiresAt: number;
  lastSignalAt: number;
  generation: number;
}

export interface GroupTypingStartResult {
  accepted: boolean;
  expiresAt: number;
  generation: number;
}

export interface GroupTypingStopResult {
  groupId: string;
  userId: string;
  fullName: string;
}

/**
 * Connection-scoped, memory-only typing state. It is intentionally not backed by
 * Durable Object storage or D1; a lost isolate simply makes indicators expire.
 */
export class GroupTypingRegistry<TSocket> {
  private readonly entries = new Map<TSocket, GroupTypingEntry>();
  private generation = 0;

  start(socket: TSocket, identity: GroupTypingIdentity, now: number): GroupTypingStartResult {
    const current = this.entries.get(socket);
    if (current && now - current.lastSignalAt < GROUP_TYPING_MIN_INTERVAL_MS) {
      return { accepted: false, expiresAt: current.expiresAt, generation: current.generation };
    }
    this.generation += 1;
    const entry: GroupTypingEntry = {
      ...identity,
      expiresAt: now + GROUP_TYPING_TTL_MS,
      lastSignalAt: now,
      generation: this.generation,
    };
    this.entries.set(socket, entry);
    return { accepted: true, expiresAt: entry.expiresAt, generation: entry.generation };
  }

  isCurrent(socket: TSocket, generation: number, now: number): boolean {
    const entry = this.entries.get(socket);
    return !!entry && entry.generation === generation && entry.expiresAt > now;
  }

  stop(socket: TSocket, now: number): GroupTypingStopResult | null {
    const entry = this.entries.get(socket);
    if (!entry) return null;
    this.entries.delete(socket);
    return this.hasActiveDevice(entry.groupId, entry.userId, now)
      ? null
      : { groupId: entry.groupId, userId: entry.userId, fullName: entry.fullName };
  }

  remove(socket: TSocket, now: number): GroupTypingStopResult | null {
    const entry = this.entries.get(socket);
    if (!entry) return null;
    this.entries.delete(socket);
    return this.hasActiveDevice(entry.groupId, entry.userId, now)
      ? null
      : { groupId: entry.groupId, userId: entry.userId, fullName: entry.fullName };
  }

  hasActiveDevice(groupId: string, userId: string, now: number): boolean {
    for (const entry of this.entries.values()) {
      if (entry.groupId === groupId && entry.userId === userId && entry.expiresAt > now) return true;
    }
    return false;
  }

  activeUsers(groupId: string, now: number): GroupTypingIdentity[] {
    const unique = new Map<string, GroupTypingIdentity>();
    for (const entry of this.entries.values()) {
      if (entry.groupId !== groupId || entry.expiresAt <= now) continue;
      if (!unique.has(entry.userId)) unique.set(entry.userId, {
        groupId: entry.groupId,
        userId: entry.userId,
        fullName: entry.fullName,
      });
    }
    return [...unique.values()];
  }
}