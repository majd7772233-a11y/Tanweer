export interface OptionOrderEntry {
  optionIds?: string[];
  rightIds?: string[];
  itemIds?: string[];
}

export interface AttemptShufflePlan {
  questionOrder: string[];
  optionOrders: Record<string, OptionOrderEntry>;
}

/**
 * Computes a deterministic 32-bit seed from attempt identity metadata so every
 * student and attempt gets an independent order while resuming always keeps
 * the exact same persisted ordering.
 */
export async function deriveShuffleSeed(seedMaterial: string): Promise<number> {
  const bytes = new TextEncoder().encode(seedMaterial);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  return (
    ((digest[0] << 24) | (digest[1] << 16) | (digest[2] << 8) | digest[3]) >>> 0
  ) || 0x9e3779b9;
}

function createMulberry32(seed: number): () => number {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function deterministicShuffle<T>(items: readonly T[], rng: () => number): T[] {
  const copy = [...items];
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

export interface ShuffleQuestionInput {
  id: string;
  questionType: string;
  options: Array<{
    id: string;
    rightId: string | null;
  }>;
}

export async function buildAttemptShufflePlan(params: {
  attemptId: string;
  homeworkId: string;
  studentId: string;
  attemptNumber: number;
  shuffleQuestions: boolean;
  shuffleOptions: boolean;
  questions: ShuffleQuestionInput[];
}): Promise<AttemptShufflePlan> {
  const baseSeed = await deriveShuffleSeed(
    `${params.attemptId}:${params.homeworkId}:${params.studentId}:${params.attemptNumber}`
  );
  const rng = createMulberry32(baseSeed);

  const rawQuestionIds = params.questions.map(q => q.id);
  const questionOrder = params.shuffleQuestions && rawQuestionIds.length > 1
    ? deterministicShuffle(rawQuestionIds, rng)
    : [...rawQuestionIds];

  const optionOrders: Record<string, OptionOrderEntry> = {};

  for (const question of params.questions) {
    const qType = question.questionType.toUpperCase();
    const optIds = question.options.map(o => o.id);

    if (qType === 'MCQ' || qType === 'TRUE_FALSE') {
      optionOrders[question.id] = {
        optionIds: params.shuffleOptions && optIds.length > 1
          ? deterministicShuffle(optIds, rng)
          : [...optIds],
      };
    } else if (qType === 'MATCHING') {
      const leftIds = params.shuffleOptions && optIds.length > 1
        ? deterministicShuffle(optIds, rng)
        : [...optIds];
      const rawRightIds = question.options
        .map(o => o.rightId)
        .filter((id): id is string => typeof id === 'string' && id.length > 0);
      let rightIds = rawRightIds.length > 1
        ? deterministicShuffle(rawRightIds, rng)
        : [...rawRightIds];
      // Prevent matching items from sitting in the exact 1-to-1 pair alignment
      if (rightIds.length > 1 && rightIds.every((rid, idx) => rid === question.options[idx]?.rightId)) {
        rightIds = [...rightIds.slice(1), rightIds[0]];
      }
      optionOrders[question.id] = {
        optionIds: leftIds,
        rightIds,
      };
    } else if (qType === 'ORDERING') {
      let itemIds = optIds.length > 1
        ? deterministicShuffle(optIds, rng)
        : [...optIds];
      if (itemIds.length > 1 && itemIds.every((id, idx) => id === optIds[idx])) {
        itemIds = [...itemIds.slice(1), itemIds[0]];
      }
      optionOrders[question.id] = {
        itemIds,
      };
    }
  }

  return { questionOrder, optionOrders };
}
