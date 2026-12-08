import { describe, expect, it } from 'vitest';
import {
  StoredOptionRecord,
  StoredQuestionKey,
  StoredQuestionRecord,
  gradeQuestionAnswer,
  normalizeTextForGrading,
} from '../src/services/homeworkGrading';
import { buildAttemptShufflePlan } from '../src/services/homeworkShuffle';

describe('Homework v2 Smart Grading Engine & Deterministic Shuffle', () => {
  it('generates distinct per-student shuffle plans and never pre-aligns MATCHING or ORDERING items', async () => {
    const questions = [
      {
        id: 'q1',
        questionType: 'MCQ',
        options: [
          { id: 'o1', rightId: null },
          { id: 'o2', rightId: null },
          { id: 'o3', rightId: null },
          { id: 'o4', rightId: null },
        ],
      },
      {
        id: 'q2',
        questionType: 'MATCHING',
        options: [
          { id: 'm1', rightId: 'r1' },
          { id: 'm2', rightId: 'r2' },
          { id: 'm3', rightId: 'r3' },
        ],
      },
      {
        id: 'q3',
        questionType: 'ORDERING',
        options: [
          { id: 's1', rightId: null },
          { id: 's2', rightId: null },
          { id: 's3', rightId: null },
        ],
      },
    ];

    const planA1 = await buildAttemptShufflePlan({
      attemptId: 'att_a1',
      homeworkId: 'hw_1',
      studentId: 'stu_A',
      attemptNumber: 1,
      shuffleQuestions: true,
      shuffleOptions: true,
      questions,
    });
    // Exact same inputs reproduce identical plan on resume
    const planA1Repeat = await buildAttemptShufflePlan({
      attemptId: 'att_a1',
      homeworkId: 'hw_1',
      studentId: 'stu_A',
      attemptNumber: 1,
      shuffleQuestions: true,
      shuffleOptions: true,
      questions,
    });
    expect(planA1Repeat).toEqual(planA1);

    const planB1 = await buildAttemptShufflePlan({
      attemptId: 'att_b1',
      homeworkId: 'hw_1',
      studentId: 'stu_B',
      attemptNumber: 1,
      shuffleQuestions: true,
      shuffleOptions: true,
      questions,
    });
    expect(planA1).not.toEqual(planB1);

    // Matching rightIds must never equal the identity alignment [r1, r2, r3]
    expect(planA1.optionOrders['q2'].rightIds).not.toEqual(['r1', 'r2', 'r3']);
    // Ordering items must never sit in canonical [s1, s2, s3] order
    expect(planA1.optionOrders['q3'].itemIds).not.toEqual(['s1', 's2', 's3']);
  });

  it('normalizes Arabic text cleanly without destructive taa marbuta distortion', () => {
    expect(normalizeTextForGrading('الْأَرْضُ')).toBe('الارض');
    expect(normalizeTextForGrading('إبْرَاهِيـــم ١٤٤٧')).toBe('ابراهيم 1447');
  });

  it('grades TRUE_FALSE, MCQ (single & multi), MATCHING, and ORDERING strictly by entity IDs', () => {
    const tfQ: StoredQuestionRecord = { id: 'q_tf', question_type: 'TRUE_FALSE', points: 2, config_json: '{}' };
    const tfOpts: StoredOptionRecord[] = [
      { id: 'tf_t', question_id: 'q_tf', option_key: 'true', option_text: 'صح', right_id: null, right_text: null, sort_order: 1 },
      { id: 'tf_f', question_id: 'q_tf', option_key: 'false', option_text: 'خطأ', right_id: null, right_text: null, sort_order: 2 },
    ];
    const tfKey: StoredQuestionKey = { answerMode: 'TRUE_FALSE', keyJson: JSON.stringify({ correctOptionIds: ['tf_t'] }) };
    expect(gradeQuestionAnswer(tfQ, tfOpts, tfKey, { selectedIds: ['tf_t'] }).awardedScore).toBe(2);
    expect(gradeQuestionAnswer(tfQ, tfOpts, tfKey, { selectedIds: ['tf_f'] }).awardedScore).toBe(0);

    const mcqQ: StoredQuestionRecord = { id: 'q_mcq', question_type: 'MCQ', points: 4, config_json: '{"multiSelect":true}' };
    const mcqOpts: StoredOptionRecord[] = [
      { id: 'o1', question_id: 'q_mcq', option_key: '1', option_text: 'أ', right_id: null, right_text: null, sort_order: 1 },
      { id: 'o2', question_id: 'q_mcq', option_key: '2', option_text: 'ب', right_id: null, right_text: null, sort_order: 2 },
      { id: 'o3', question_id: 'q_mcq', option_key: '3', option_text: 'ج', right_id: null, right_text: null, sort_order: 3 },
    ];
    const mcqKey: StoredQuestionKey = {
      answerMode: 'MCQ',
      keyJson: JSON.stringify({ correctOptionIds: ['o1', 'o3'], partialCredit: true }),
    };
    expect(gradeQuestionAnswer(mcqQ, mcqOpts, mcqKey, { selectedIds: ['o3', 'o1'] }).awardedScore).toBe(4);
    expect(gradeQuestionAnswer(mcqQ, mcqOpts, mcqKey, { selectedIds: ['o1'] }).awardedScore).toBe(2);

    const matchQ: StoredQuestionRecord = { id: 'q_match', question_type: 'MATCHING', points: 4, config_json: '{}' };
    const matchOpts: StoredOptionRecord[] = [
      { id: 'l1', question_id: 'q_match', option_key: '1', option_text: '1', right_id: 'r1', right_text: 'A', sort_order: 1 },
      { id: 'l2', question_id: 'q_match', option_key: '2', option_text: '2', right_id: 'r2', right_text: 'B', sort_order: 2 },
    ];
    const matchKey: StoredQuestionKey = {
      answerMode: 'MATCHING',
      keyJson: JSON.stringify({ pairs: { l1: 'r1', l2: 'r2' }, partialCredit: true }),
    };
    const mHalf = gradeQuestionAnswer(matchQ, matchOpts, matchKey, {
      pairs: [
        { leftId: 'l1', rightId: 'r1' },
        { leftId: 'l2', rightId: 'r1' },
      ],
    });
    expect(mHalf.awardedScore).toBe(2);

    const orderQ: StoredQuestionRecord = { id: 'q_ord', question_type: 'ORDERING', points: 3, config_json: '{}' };
    const orderOpts: StoredOptionRecord[] = [
      { id: 's1', question_id: 'q_ord', option_key: '1', option_text: 'First', right_id: null, right_text: null, sort_order: 1 },
      { id: 's2', question_id: 'q_ord', option_key: '2', option_text: 'Second', right_id: null, right_text: null, sort_order: 2 },
      { id: 's3', question_id: 'q_ord', option_key: '3', option_text: 'Third', right_id: null, right_text: null, sort_order: 3 },
    ];
    const orderKey: StoredQuestionKey = {
      answerMode: 'ORDERING',
      keyJson: JSON.stringify({ correctOrderIds: ['s1', 's2', 's3'] }),
    };
    expect(gradeQuestionAnswer(orderQ, orderOpts, orderKey, { orderedIds: ['s1', 's2', 's3'] }).decision).toBe('AUTO_CORRECT');
    expect(gradeQuestionAnswer(orderQ, orderOpts, orderKey, { orderedIds: ['s2', 's1', 's3'] }).awardedScore).toBe(0);
  });

  it('grades multi-blank FILL_BLANK with typo tolerance and full audit trail', () => {
    const q: StoredQuestionRecord = { id: 'q_fb', question_type: 'FILL_BLANK', points: 4, config_json: '{"blankCount":2}' };
    const key: StoredQuestionKey = {
      answerMode: 'FILL_BLANK',
      keyJson: JSON.stringify({
        blanks: [
          { accepted: ['الرياض'], allowFuzzy: true },
          { accepted: ['الرياضيات', 'الحساب'], allowFuzzy: true },
        ],
      }),
    };

    const res = gradeQuestionAnswer(q, [], key, { blanks: ['الرياض', 'الرياصيات'] });
    expect(res.awardedScore).toBe(4);
    expect(res.decision).toBe('SPELL_TOLERANT');
    expect(res.originalAnswerText).toBe('الرياض | الرياصيات');
    expect(res.normalizedAnswerText).toBe('الرياض الرياصيات');
    expect(res.decisionReason).toContain('#1');
    expect(res.decisionReason).toContain('#2');

    // Short ambiguous word typo flags NEEDS_TEACHER_REVIEW rather than blindly awarding
    const shortRes = gradeQuestionAnswer(
      { id: 'q_fb2', question_type: 'FILL_BLANK', points: 2, config_json: '{}' },
      [],
      { answerMode: 'FILL_BLANK', keyJson: JSON.stringify({ blanks: [{ accepted: ['التاريخ'] }] }) },
      { blanks: ['التريخ'] }
    );
    expect(shortRes.decision).toBe('NEEDS_TEACHER_REVIEW');
    expect(shortRes.needsReview).toBe(true);
  });

  it('enforces strict numeric matching on HISTORY_DATE without Levenshtein typo tolerance on wrong years', () => {
    const q: StoredQuestionRecord = { id: 'q_hd', question_type: 'HISTORY_DATE', points: 5, config_json: '{}' };
    const key: StoredQuestionKey = {
      answerMode: 'HISTORY_DATE',
      keyJson: JSON.stringify({ correctDate: '622 م', acceptedDates: ['1 هـ'] }),
    };

    const exact = gradeQuestionAnswer(q, [], key, { text: '٦٢٢ ميلادي' });
    expect(exact.decision).toBe('AUTO_CORRECT');
    expect(exact.awardedScore).toBe(5);

    // 623 differs by 1 digit from 622 -> MUST be rejected (0 points), NOT treated as a typo!
    const offByOne = gradeQuestionAnswer(q, [], key, { text: '623 م' });
    expect(offByOne.decision).toBe('INCORRECT');
    expect(offByOne.awardedScore).toBe(0);
    expect(offByOne.needsReview).toBe(false);

    // Calendar mismatch (622 هـ vs 622 م) -> flags NEEDS_TEACHER_REVIEW
    const eraWrong = gradeQuestionAnswer(q, [], key, { text: '622 هـ' });
    expect(eraWrong.decision).toBe('NEEDS_TEACHER_REVIEW');
    expect(eraWrong.awardedScore).toBe(0);
    expect(eraWrong.needsReview).toBe(true);
  });

  it('guards against negation & antonyms and awards rubric partial credit on QURAN_MEANING / HADITH_MEANING / TRANSLATION', () => {
    const qQuran: StoredQuestionRecord = { id: 'q_qr', question_type: 'QURAN_MEANING', points: 6, config_json: '{}' };
    const kQuran: StoredQuestionKey = {
      answerMode: 'QURAN_MEANING',
      keyJson: JSON.stringify({ correctAnswer: 'طلب الاستعانة والهداية إلى الطريق المستقيم' }),
      rubricPointsJson: JSON.stringify([
        { text: 'طلب الاستعانة', alternates: ['الاستعانة بالله'], weight: 1 },
        { text: 'الهداية', alternates: ['الارشاد', 'الثبات'], weight: 1 },
        { text: 'الطريق المستقيم', alternates: ['الصراط المستقيم', 'طريق الحق'], weight: 1 },
      ]),
    };

    const partial = gradeQuestionAnswer(qQuran, [], kQuran, { text: 'الهداية الى الصراط المستقيم' });
    expect(partial.awardedScore).toBe(4); // 2/3 of 6
    expect(partial.needsReview).toBe(true);

    const kTranslation: StoredQuestionKey = {
      answerMode: 'TRANSLATION',
      keyJson: JSON.stringify({ correctAnswer: 'العلم نور ويساعد الإنسان' }),
    };
    const qTrans: StoredQuestionRecord = { id: 'q_tr', question_type: 'TRANSLATION', points: 4, config_json: '{}' };
    // Student added "لا" negating the meaning!
    const negated = gradeQuestionAnswer(qTrans, [], kTranslation, { text: 'العلم لا يساعد الإنسان' });
    expect(negated.decision).toBe('INCORRECT');
    expect(negated.awardedScore).toBe(0);
    expect(negated.needsReview).toBe(true);

    // Antonym polarity conflict
    const qHadith: StoredQuestionRecord = { id: 'q_had', question_type: 'HADITH_MEANING', points: 5, config_json: '{}' };
    const kHadith: StoredQuestionKey = {
      answerMode: 'HADITH_MEANING',
      keyJson: JSON.stringify({ correctAnswer: 'الصدق يهدي إلى البر' }),
    };
    const antonym = gradeQuestionAnswer(qHadith, [], kHadith, { text: 'الكذب يهدي إلى البر' });
    expect(antonym.decision).toBe('INCORRECT');
    expect(antonym.awardedScore).toBe(0);
    expect(antonym.needsReview).toBe(true);
  });
});
