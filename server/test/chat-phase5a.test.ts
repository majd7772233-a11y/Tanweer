import { describe, expect, it } from 'vitest';
import {
  CHAT_REACTION_EMOJIS,
  aggregateChatRecipientDevices,
  isSamePersistedChatMessage,
  resolveChatDeliveryStatus,
  validateChatMessageText,
} from '../src/services/chat';

describe('phase 5A recipient aggregation', () => {
  it('aggregates multiple active installations into one recipient account', () => {
    expect(aggregateChatRecipientDevices([
      { user_id: 'student-1', delivered_at: 10, read_at: 11, read_receipts_enabled: 1, user_read_receipts_enabled: 1 },
      { user_id: 'student-1', delivered_at: null, read_at: null, read_receipts_enabled: 1, user_read_receipts_enabled: 1 },
      { user_id: 'student-2', delivered_at: 12, read_at: null, read_receipts_enabled: 1, user_read_receipts_enabled: 1 },
    ])).toEqual({
      recipientCount: 2,
      deliveredCount: 2,
      readCount: 1,
      readReceiptEligibleCount: 2,
      status: 'DELIVERED_TO_ALL',
    });
  });

  it('excludes an opted-out account from read completion without hiding its delivery', () => {
    expect(aggregateChatRecipientDevices([
      { user_id: 'student-1', delivered_at: 10, read_at: null, read_receipts_enabled: 1, user_read_receipts_enabled: 0 },
      { user_id: 'student-1', delivered_at: null, read_at: null, read_receipts_enabled: 1, user_read_receipts_enabled: 0 },
      { user_id: 'student-2', delivered_at: 12, read_at: 13, read_receipts_enabled: 1, user_read_receipts_enabled: 1 },
    ])).toEqual({
      recipientCount: 2,
      deliveredCount: 2,
      readCount: 1,
      readReceiptEligibleCount: 1,
      status: 'READ_BY_ALL',
    });
  });
});

describe('phase 5A chat delivery semantics', () => {
  it('keeps a message at server-sent when there are no confirmed recipients', () => {
    expect(resolveChatDeliveryStatus({
      recipientCount: 0,
      deliveredCount: 0,
      readCount: 0,
      readReceiptEligibleCount: 0,
    })).toBe('SENT_TO_SERVER');
  });

  it('does not show delivered until every recipient account has a delivery acknowledgement', () => {
    expect(resolveChatDeliveryStatus({
      recipientCount: 2,
      deliveredCount: 1,
      readCount: 1,
      readReceiptEligibleCount: 2,
    })).toBe('SENT_TO_SERVER');
  });

  it('shows delivered when every recipient account has at least one delivery acknowledgement', () => {
    expect(resolveChatDeliveryStatus({
      recipientCount: 2,
      deliveredCount: 2,
      readCount: 1,
      readReceiptEligibleCount: 2,
    })).toBe('DELIVERED_TO_ALL');
  });

  it('uses only read-receipt-eligible recipient accounts for read completion', () => {
    expect(resolveChatDeliveryStatus({
      recipientCount: 2,
      deliveredCount: 2,
      readCount: 1,
      readReceiptEligibleCount: 1,
    })).toBe('READ_BY_ALL');
  });

  it('shows read-by-all when every eligible recipient account has read the message', () => {
    expect(resolveChatDeliveryStatus({
      recipientCount: 2,
      deliveredCount: 2,
      readCount: 2,
      readReceiptEligibleCount: 2,
    })).toBe('READ_BY_ALL');
  });

  it('includes reply target in idempotency identity', () => {
    const persisted = {
      group_id: 'group-1',
      sender_id: 'teacher-1',
      text: 'A reply',
      timestamp: 100,
      reply_to_message_id: 'parent-1',
    };
    expect(isSamePersistedChatMessage(persisted, {
      groupId: 'group-1',
      senderId: 'teacher-1',
      text: 'A reply',
      replyToMessageId: 'parent-1',
    })).toBe(true);
    expect(isSamePersistedChatMessage(persisted, {
      groupId: 'group-1',
      senderId: 'teacher-1',
      text: 'A reply',
      replyToMessageId: 'parent-2',
    })).toBe(false);
  });

  it('uses a bounded reaction allowlist', () => {
    expect(CHAT_REACTION_EMOJIS).toContain('👍');
    expect(CHAT_REACTION_EMOJIS).toContain('❤️');
    expect(CHAT_REACTION_EMOJIS).not.toContain('<script>');
  });

  it('validates message length by Unicode code points', () => {
    expect(validateChatMessageText('مرحبا 👋').valid).toBe(true);
    expect(validateChatMessageText('   ').valid).toBe(false);
    expect(validateChatMessageText('😀'.repeat(2001))).toMatchObject({
      valid: false,
      code: 'MESSAGE_TOO_LONG',
    });
  });
});
