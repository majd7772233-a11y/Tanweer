import { describe, expect, it } from 'vitest';
import {
  validateGroupChatPollDraft,
  validateGroupChatPollVoteSelection,
} from '../src/services/groupChatFeatures';

const NOW = 1_800_000_000_000;

describe('Phase 6.6 group poll validation', () => {
  it('trims and accepts a valid poll with two to six options', () => {
    const result = validateGroupChatPollDraft({
      question: '  Best topic?  ',
      options: ['  Algebra ', 'Geometry'],
      allowMultiple: true,
      hideVoters: true,
    }, NOW);

    expect(result).toEqual({
      valid: true,
      question: 'Best topic?',
      options: ['Algebra', 'Geometry'],
      allowMultiple: true,
      hideVoters: true,
      closesAt: null,
    });
  });

  it('rejects empty questions, fewer than two options, and more than six options', () => {
    expect(validateGroupChatPollDraft({ question: '', options: ['A', 'B'] }, NOW)).toEqual({ valid: false, code: 'INVALID_POLL' });
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['A'] }, NOW)).toEqual({ valid: false, code: 'INVALID_POLL' });
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['A', 'B', 'C', 'D', 'E', 'F', 'G'] }, NOW)).toEqual({ valid: false, code: 'INVALID_POLL' });
  });

  it('rejects duplicate options case-insensitively and trims before comparing', () => {
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['Math', ' math '] }, NOW)).toEqual({ valid: false, code: 'DUPLICATE_POLL_OPTIONS' });
  });

  it('accepts only a future close time within the thirty-day window', () => {
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['A', 'B'], closesAt: NOW + 1_000 }, NOW).valid).toBe(true);
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['A', 'B'], closesAt: NOW }, NOW)).toEqual({ valid: false, code: 'INVALID_POLL_CLOSE_TIME' });
    expect(validateGroupChatPollDraft({ question: 'Q', options: ['A', 'B'], closesAt: NOW + 31 * 24 * 60 * 60 * 1000 }, NOW)).toEqual({ valid: false, code: 'INVALID_POLL_CLOSE_TIME' });
  });

  it('requires exactly one option for single-choice polls', () => {
    const valid = new Set(['a', 'b']);
    expect(validateGroupChatPollVoteSelection(['a'], false, valid)).toEqual({ valid: true, optionIds: ['a'] });
    expect(validateGroupChatPollVoteSelection([], false, valid)).toEqual({ valid: false, code: 'SINGLE_CHOICE_POLL' });
    expect(validateGroupChatPollVoteSelection(['a', 'b'], false, valid)).toEqual({ valid: false, code: 'SINGLE_CHOICE_POLL' });
  });

  it('allows an empty multi-choice selection to withdraw votes but rejects foreign, duplicate, or malformed option IDs', () => {
    const valid = new Set(['a', 'b']);
    expect(validateGroupChatPollVoteSelection([], true, valid)).toEqual({ valid: true, optionIds: [] });
    expect(validateGroupChatPollVoteSelection(['a', 'b'], true, valid)).toEqual({ valid: true, optionIds: ['a', 'b'] });
    expect(validateGroupChatPollVoteSelection(['outside'], true, valid)).toEqual({ valid: false, code: 'INVALID_POLL_OPTION' });
    expect(validateGroupChatPollVoteSelection(['a', 'a'], true, valid)).toEqual({ valid: false, code: 'INVALID_POLL_VOTE' });
    expect(validateGroupChatPollVoteSelection([null], true, valid)).toEqual({ valid: false, code: 'INVALID_POLL_VOTE' });
  });
});