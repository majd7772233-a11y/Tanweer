import { describe, expect, it } from 'vitest';
import { GROUP_CHAT_MESSAGES_TIMELINE_SQL } from '../src/services/chat';

describe('group chat history timeline SQL', () => {
  it('keeps USER and SYSTEM UNION ALL projections at the same column count', () => {
    const projections = GROUP_CHAT_MESSAGES_TIMELINE_SQL.split(/\bUNION ALL\b/i);
    expect(projections).toHaveLength(2);

    const countSelectedColumns = (projection: string): number => {
      const selectMatch = projection.match(/\bSELECT\b([\s\S]*?)\bFROM\b/i);
      expect(selectMatch, 'each timeline branch must have a SELECT projection').not.toBeNull();
      return selectMatch![1].split(',').length;
    };

    expect(countSelectedColumns(projections[0])).toBe(countSelectedColumns(projections[1]));
    expect(projections[1]).toMatch(/NULL\s+AS\s+topic_id/i);
  });
});
