import { describe, expect, it } from 'vitest';
import {
  GROUP_TYPING_MIN_INTERVAL_MS,
  GROUP_TYPING_TTL_MS,
  GroupTypingRegistry,
  shouldDeliverGroupTypingEvent,
} from '../src/realtime/GroupTypingRegistry';

describe('ephemeral group typing registry', () => {
  it('accepts an initial start and throttles rapid refresh frames', () => {
    const registry = new GroupTypingRegistry<string>();
    const identity = { groupId: 'g1', userId: 'u1', fullName: 'User One' };
    const first = registry.start('socket-a', identity, 10_000);
    expect(first.accepted).toBe(true);
    expect(first.expiresAt).toBe(10_000 + GROUP_TYPING_TTL_MS);
    expect(registry.start('socket-a', identity, 10_000 + GROUP_TYPING_MIN_INTERVAL_MS - 1).accepted).toBe(false);
    expect(registry.start('socket-a', identity, 10_000 + GROUP_TYPING_MIN_INTERVAL_MS).accepted).toBe(true);
  });

  it('keeps devices for the same account as one active typing identity', () => {
    const registry = new GroupTypingRegistry<string>();
    const identity = { groupId: 'g1', userId: 'u1', fullName: 'User One' };
    registry.start('phone', identity, 1_000);
    registry.start('tablet', identity, 1_000);
    expect(registry.activeUsers('g1', 1_100)).toEqual([identity]);
    expect(registry.stop('phone', 1_200)).toBeNull();
    expect(registry.hasActiveDevice('g1', 'u1', 1_200)).toBe(true);
    expect(registry.remove('tablet', 1_300)).toEqual(identity);
  });

  it('allows a new typing burst immediately after a stop', () => {
    const registry = new GroupTypingRegistry<string>();
    const identity = { groupId: 'g1', userId: 'u1', fullName: 'User One' };
    registry.start('socket-a', identity, 10_000);
    expect(registry.stop('socket-a', 10_100)).toEqual(identity);
    expect(registry.start('socket-a', identity, 10_200).accepted).toBe(true);
  });
  it('isolates typing identities by group', () => {
    const registry = new GroupTypingRegistry<string>();
    registry.start('a', { groupId: 'g1', userId: 'u1', fullName: 'One' }, 10);
    registry.start('b', { groupId: 'g2', userId: 'u1', fullName: 'One' }, 10);
    expect(registry.activeUsers('g1', 20).map(item => item.userId)).toEqual(['u1']);
    expect(registry.activeUsers('g2', 20).map(item => item.userId)).toEqual(['u1']);
    expect(registry.stop('a', 30)?.groupId).toBe('g1');
    expect(registry.hasActiveDevice('g2', 'u1', 30)).toBe(true);
  });

  it('delivers typing only to other users in the same group', () => {
    const sender = { groupId: 'g1', userId: 'u1' };
    expect(shouldDeliverGroupTypingEvent({ groupId: 'g1', userId: 'u2' }, sender)).toBe(true);
    expect(shouldDeliverGroupTypingEvent({ groupId: 'g1', userId: 'u1' }, sender)).toBe(false);
    expect(shouldDeliverGroupTypingEvent({ groupId: 'g2', userId: 'u2' }, sender)).toBe(false);
  });
  it('expires typing without persisting a timer or requiring a stop packet', () => {
    const registry = new GroupTypingRegistry<string>();
    registry.start('a', { groupId: 'g1', userId: 'u1', fullName: 'One' }, 100);
    expect(registry.activeUsers('g1', 100 + GROUP_TYPING_TTL_MS - 1)).toHaveLength(1);
    expect(registry.activeUsers('g1', 100 + GROUP_TYPING_TTL_MS)).toHaveLength(0);
    expect(registry.hasActiveDevice('g1', 'u1', 100 + GROUP_TYPING_TTL_MS)).toBe(false);
  });

  it('rejects a delayed async start after a stop has already arrived', () => {
    const registry = new GroupTypingRegistry<string>();
    const identity = { groupId: 'g1', userId: 'u1', fullName: 'User One' };
    const start = registry.start('a', identity, 1_000);
    expect(registry.stop('a', 1_100)).toEqual(identity);
    expect(registry.isCurrent('a', start.generation, 1_200)).toBe(false);
  });
});