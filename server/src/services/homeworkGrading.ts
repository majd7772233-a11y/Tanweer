export type AutoDecision =
  | 'AUTO_CORRECT'
  | 'SPELL_TOLERANT'
  | 'NEEDS_TEACHER_REVIEW'
  | 'INCORRECT'
  | 'MANUAL_REQUIRED';

export interface GradeAnswerResult {
  originalAnswerText: string | null;
  normalizedAnswerText: string | null;
  selectedIds: string[] | null;
  answerPayload: unknown;
  similarityScore: number | null;
  decision: AutoDecision;
  decisionReason: string;
  autoScore: number;
  awardedScore: number;
  maxScore: number;
  needsReview: boolean;
  matchedAlternateText: string | null;
  matchedKeywords: string[];
  achievedPoints: string[];
  missingPoints: string[];
  hasSemanticConflict: boolean;
}

export interface StoredQuestionKey {
  answerMode: string;
  keyJson: string;
  rubricPointsJson?: string | null;
  acceptedAlternatesJson?: string | null;
}

export interface StoredQuestionRecord {
  id: string;
  question_type: string;
  points: number;
  config_json: string | null;
}

export interface StoredOptionRecord {
  id: string;
  question_id: string;
  option_key: string;
  option_text: string;
  right_id: string | null;
  right_text: string | null;
  sort_order: number;
}

export interface RubricPoint {
  text: string;
  alternates?: string[];
  weight?: number;
}

function detectLanguage(text: string): 'AR' | 'EN' {
  const hasArabic = /[\u0600-\u06FF]/.test(text);
  const hasLatin = /[A-Za-z]/.test(text);
  if (hasLatin && !hasArabic) return 'EN';
  return 'AR';
}

// Removes Arabic diacritics, tatweel, unifies alef forms, normalizes digits,
// expands English contractions, and standardizes punctuation/whitespace WITHOUT
// blindly collapsing taa marbuta or hamza seats inside the core normalization.
export function normalizeTextForGrading(raw: string): string {
  if (!raw) return '';
  let text = raw.normalize('NFKC');

  // Arabic diacritics & Quranic marks
  text = text.replace(/[\u0610-\u061A\u064B-\u065F\u0670\u06D6-\u06ED]/g, '');
  // Tatweel
  text = text.replace(/\u0640/g, '');
  // Alef variants -> bare alef
  text = text.replace(/[أإآٱ]/g, 'ا');
  // Alef maksura vs yaa -> unify trailing/general orthographic confusion gently
  text = text.replace(/ى/g, 'ي');
  // Convert Arabic-Indic & Extended Arabic-Indic digits to ASCII digits
  text = text.replace(/[٠-٩]/g, ch => String(ch.charCodeAt(0) - 0x0660));
  text = text.replace(/[۰-۹]/g, ch => String(ch.charCodeAt(0) - 0x06f0));
  // Lowercase Latin characters
  text = text.toLowerCase();
  // Expand common English negative/auxiliary contractions prior to punctuation stripping
  text = text
    .replace(/\bcan't\b/g, 'cannot')
    .replace(/\bwon't\b/g, 'will not')
    .replace(/\bn't\b/g, ' not')
    .replace(/\bi'm\b/g, 'i am')
    .replace(/\bit's\b/g, 'it is')
    .replace(/\bthat's\b/g, 'that is');
  // Normalize Arabic/English punctuation & symbols to spaces
  text = text.replace(/[.,،؛:?؟!"'()[\]{}<>«»\\/|_*~`@#$%^&+=–—-]+/g, ' ');
  // Collapse whitespace
  text = text.replace(/\s+/g, ' ').trim();
  return text;
}

// Strips definite article "ال" prefixes when comparing noun concepts
function stripArabicDefiniteArticle(normalized: string): string {
  return normalized
    .split(' ')
    .map(tok => (tok.length > 3 && tok.startsWith('ال') ? tok.slice(2) : tok))
    .join(' ')
    .trim();
}

// Secondary soft comparison helper (only used after negation & antonym guards pass)
function softTaaMarbutaVariant(normalized: string): string {
  return normalized.replace(/ة\b/g, 'ه');
}

// Secondary cautious hamza-seat variant (مؤمن <-> مومن, مسؤول <-> مسول, هيئة <-> هيئه)
function softMissingHamzaVariant(normalized: string): string {
  return softTaaMarbutaVariant(normalized)
    .replace(/ؤ/g, 'و')
    .replace(/ئ/g, 'ي')
    .replace(/ء/g, '');
}

// Secondary hamza carrier equivalence (مسؤول <-> مسئول, شؤون <-> شئون)
function softHamzaCarrierVariant(normalized: string): string {
  return softTaaMarbutaVariant(normalized).replace(/[ؤئ]/g, 'ء');
}

const ARABIC_NEGATION_TOKENS = new Set([
  'لا', 'لم', 'لن', 'ليس', 'ليست', 'ليسوا', 'ما', 'غير', 'دون', 'بدون', 'بلا', 'عدم', 'كلا',
]);
const ENGLISH_NEGATION_TOKENS = new Set([
  'no', 'not', 'never', 'none', 'nothing', 'neither', 'nor', 'without', 'cannot',
]);

const ARABIC_STOPWORDS = new Set(['في', 'من', 'على', 'الى', 'عن', 'و', 'او', 'هو', 'هي', 'ان', 'أن']);
const ENGLISH_STOPWORDS = new Set(['the', 'a', 'an', 'of', 'to', 'in', 'on', 'is', 'are', 'and', 'or']);

const ANTONYM_PAIRS: Array<[string, string]> = [
  ['صحيح', 'خطا'],
  ['حق', 'باطل'],
  ['حلال', 'حرام'],
  ['طاعة', 'معصية'],
  ['مؤمن', 'كافر'],
  ['ايمان', 'كفر'],
  ['توحيد', 'شرك'],
  ['الجنة', 'النار'],
  ['الصدق', 'الكذب'],
  ['الخير', 'الشر'],
  ['نور', 'ظلام'],
  ['عدل', 'ظلم'],
  ['نفع', 'ضر'],
  ['امر', 'نهي'],
  ['يزيد', 'ينقص'],
  ['موجب', 'سالب'],
  ['اكبر', 'اصغر'],
  ['شمال', 'جنوب'],
  ['شرق', 'غرب'],
  ['يستقيم', 'ينحرف'],
  ['true', 'false'],
  ['yes', 'no'],
  ['allow', 'forbid'],
  ['forbid', 'permit'],
  ['increase', 'decrease'],
  ['accept', 'reject'],
  ['before', 'after'],
  ['always', 'never'],
  ['right', 'wrong'],
  ['good', 'bad'],
  ['light', 'darkness'],
  ['hot', 'cold'],
  ['success', 'failure'],
  ['obey', 'disobey'],
];

function extractTokens(normalized: string): string[] {
  return normalized ? normalized.split(' ').filter(Boolean) : [];
}

function extractNumericTokens(normalized: string): string[] {
  return extractTokens(normalized).filter(tok => /^\d+(?:\.\d+)?$/.test(tok));
}

function hasNumericConflict(studentNorm: string, targetNorm: string): boolean {
  const sNums = extractNumericTokens(studentNorm).sort();
  const tNums = extractNumericTokens(targetNorm).sort();
  if (sNums.length === 0 && tNums.length === 0) return false;
  if (sNums.length !== tNums.length) return true;
  return sNums.some((val, idx) => val !== tNums[idx]);
}

function hasPolarityConflict(studentNorm: string, targetNorm: string): boolean {
  const sTokens = new Set(extractTokens(studentNorm));
  const tTokens = new Set(extractTokens(targetNorm));

  const sNeg = [...sTokens].some(t => ARABIC_NEGATION_TOKENS.has(t) || ENGLISH_NEGATION_TOKENS.has(t));
  const tNeg = [...tTokens].some(t => ARABIC_NEGATION_TOKENS.has(t) || ENGLISH_NEGATION_TOKENS.has(t));
  if (sNeg !== tNeg) return true;

  for (const [rawA, rawB] of ANTONYM_PAIRS) {
    const a = stripArabicDefiniteArticle(normalizeTextForGrading(rawA));
    const b = stripArabicDefiniteArticle(normalizeTextForGrading(rawB));
    const sNoAl = new Set(extractTokens(stripArabicDefiniteArticle(studentNorm)));
    const tNoAl = new Set(extractTokens(stripArabicDefiniteArticle(targetNorm)));
    const studentHasA = sTokens.has(a) || sNoAl.has(a);
    const studentHasB = sTokens.has(b) || sNoAl.has(b);
    const targetHasA = tTokens.has(a) || tNoAl.has(a);
    const targetHasB = tTokens.has(b) || tNoAl.has(b);
    if ((studentHasA && targetHasB && !targetHasA) || (studentHasB && targetHasA && !targetHasB)) {
      return true;
    }
  }
  return false;
}

export function damerauLevenshteinDistance(a: string, b: string): number {
  const n = a.length;
  const m = b.length;
  if (n === 0) return m;
  if (m === 0) return n;

  const dp: number[][] = Array.from({ length: n + 1 }, () => new Array(m + 1).fill(0));
  for (let i = 0; i <= n; i++) dp[i][0] = i;
  for (let j = 0; j <= m; j++) dp[0][j] = j;

  for (let i = 1; i <= n; i++) {
    for (let j = 1; j <= m; j++) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1;
      let val = Math.min(
        dp[i - 1][j] + 1,
        dp[i][j - 1] + 1,
        dp[i - 1][j - 1] + cost
      );
      if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) {
        val = Math.min(val, dp[i - 2][j - 2] + cost);
      }
      dp[i][j] = val;
    }
  }
  return dp[n][m];
}

export function computeStringSimilarity(a: string, b: string): number {
  if (!a && !b) return 1;
  if (!a || !b) return 0;
  if (a === b) return 1;
  const maxLen = Math.max(a.length, b.length);
  const dist = damerauLevenshteinDistance(a, b);
  return Math.max(0, 1 - dist / maxLen);
}

function tokenJaccardSimilarity(a: string, b: string): number {
  const lang = detectLanguage(`${a} ${b}`);
  const stop = lang === 'EN' ? ENGLISH_STOPWORDS : ARABIC_STOPWORDS;
  const filterStop = (s: string) =>
    extractTokens(stripArabicDefiniteArticle(s)).filter(t => !stop.has(t));
  const ta = new Set(filterStop(a));
  const tb = new Set(filterStop(b));
  if (ta.size === 0 || tb.size === 0) return 0;
  let intersection = 0;
  for (const tok of ta) {
    if (tb.has(tok)) intersection++;
  }
  const union = ta.size + tb.size - intersection;
  return union === 0 ? 0 : intersection / union;
}

function areTokensTransposedMatch(studentNoAl: string, targetNoAl: string): boolean {
  const sToks = extractTokens(studentNoAl);
  const tToks = extractTokens(targetNoAl);
  if (sToks.length < 2 || sToks.length !== tToks.length) return false;
  const used = new Set<number>();
  for (const st of sToks) {
    let found = false;
    for (let i = 0; i < tToks.length; i++) {
      if (used.has(i)) continue;
      if (softMissingHamzaVariant(st) === softMissingHamzaVariant(tToks[i])) {
        used.add(i);
        found = true;
        break;
      }
    }
    if (!found) return false;
  }
  return true;
}

function isConciseVsExpandedMatch(studentNorm: string, targetNorm: string): boolean {
  const lang = detectLanguage(`${studentNorm} ${targetNorm}`);
  const stop = lang === 'EN' ? ENGLISH_STOPWORDS : ARABIC_STOPWORDS;
  const sToks = extractTokens(stripArabicDefiniteArticle(studentNorm)).filter(t => !stop.has(t));
  const tToks = extractTokens(stripArabicDefiniteArticle(targetNorm)).filter(t => !stop.has(t));
  if (sToks.length === 0 || tToks.length === 0) return false;
  // Every essential word of target must appear accurately in student answer, and length ratio stays concise (<= 2.5x)
  if (sToks.length > Math.max(tToks.length * 2.5, tToks.length + 3)) return false;
  return tToks.every(tt =>
    sToks.some(st => softMissingHamzaVariant(st) === softMissingHamzaVariant(tt))
  );
}

export function normalizeHistoryDateToken(raw: string): {
  asciiDate: string;
  yearNumber: number | null;
  era: 'AH' | 'AD' | 'BCE' | null;
  parts: string[];
} {
  let text = raw.normalize('NFKC');
  text = text.replace(/[\u0610-\u061A\u064B-\u065F\u0670\u0640]/g, '');
  text = text.replace(/[٠-٩]/g, ch => String(ch.charCodeAt(0) - 0x0660));
  text = text.replace(/[۰-۹]/g, ch => String(ch.charCodeAt(0) - 0x06f0));
  text = text.toLowerCase().trim();

  let era: 'AH' | 'AD' | 'BCE' | null = null;
  if (/(?:^|[\s\d])(ق\.?\s*م|bce|bc)(?:$|[\s\d])/.test(text)) {
    era = 'BCE';
  } else if (/(?:^|[\s\d])(هـ|هجري|ه|ah)(?:$|[\s\d])/.test(text)) {
    era = 'AH';
  } else if (/(?:^|[\s\d])(ميلادي|ad|ce|م)(?:$|[\s\d])/.test(text)) {
    era = 'AD';
  }

  const numericOnly = text
    .replace(/(ق\.?\s*م|هجري|ميلادي|هـ|bce|bc|ah|ad|ce|م|ه)/g, ' ')
    .replace(/[\/.\-_,،]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();

  const rawParts = numericOnly.split(' ').filter(Boolean).map(p => {
    if (/^\d+$/.test(p)) return String(parseInt(p, 10));
    return p;
  });

  let yearNumber: number | null = null;
  if (rawParts.length === 1 && /^\d+$/.test(rawParts[0])) {
    yearNumber = parseInt(rawParts[0], 10);
  } else if (rawParts.length >= 2) {
    const fourDigit = rawParts.find(p => /^\d{3,4}$/.test(p));
    if (fourDigit) yearNumber = parseInt(fourDigit, 10);
  }

  return {
    asciiDate: rawParts.join('-'),
    yearNumber,
    era,
    parts: rawParts,
  };
}

function compareTextCandidate(
  studentRaw: string,
  expectedCandidates: string[],
  maxPoints: number,
  options: { allowFuzzy?: boolean; isMeaningMode?: boolean } = {}
): {
  similarity: number;
  decision: AutoDecision;
  reason: string;
  awardedScore: number;
  needsReview: boolean;
  matchedAlternateText: string | null;
  hasSemanticConflict: boolean;
} {
  const allowFuzzy = options.allowFuzzy !== false;
  const studentNorm = normalizeTextForGrading(studentRaw);
  if (!studentNorm) {
    return {
      similarity: 0,
      decision: 'INCORRECT',
      reason: 'إجابة فارغة',
      awardedScore: 0,
      needsReview: false,
      matchedAlternateText: null,
      hasSemanticConflict: false,
    };
  }

  const studentNoAl = stripArabicDefiniteArticle(studentNorm);
  const studentSoft = softTaaMarbutaVariant(studentNoAl);
  const studentHamzaSoft = softMissingHamzaVariant(studentNoAl);
  const studentHamzaCarrier = softHamzaCarrierVariant(studentNoAl);

  let bestSimilarity = 0;
  let bestTargetLen = studentNoAl.length;
  let bestCandidateRaw: string | null = null;
  let hasDirectOrNormalizedMatch = false;
  let hasTaaOnlyMatch = false;
  let hasHamzaSeatMatch = false;
  let hasTransposedWordMatch = false;
  let hasExpandedConceptMatch = false;
  let bestHasReplacedOrMissingConcept = false;
  let semanticConflict = false;

  const hasConceptSubstitution = (sNoAl: string, tNoAl: string): boolean => {
    const lang = detectLanguage(`${sNoAl} ${tNoAl}`);
    const stop = lang === 'EN' ? ENGLISH_STOPWORDS : ARABIC_STOPWORDS;
    const sToks = extractTokens(sNoAl).filter(t => !stop.has(t)).map(softMissingHamzaVariant);
    const tToks = extractTokens(tNoAl).filter(t => !stop.has(t)).map(softMissingHamzaVariant);
    if (tToks.length < 2) return false;
    return !tToks.every(tt =>
      sToks.some(st => {
        if (softTaaMarbutaVariant(st) === softTaaMarbutaVariant(tt)) return true;
        if (Math.max(st.length, tt.length) <= 5) return false;
        return computeStringSimilarity(st, tt) >= 0.86;
      })
    );
  };

  for (const rawCandidate of expectedCandidates) {
    const targetNorm = normalizeTextForGrading(rawCandidate);
    if (!targetNorm) continue;

    if (hasPolarityConflict(studentNorm, targetNorm) || hasNumericConflict(studentNorm, targetNorm)) {
      semanticConflict = true;
      continue;
    }

    const targetNoAl = stripArabicDefiniteArticle(targetNorm);
    const targetSoft = softTaaMarbutaVariant(targetNoAl);
    const targetHamzaSoft = softMissingHamzaVariant(targetNoAl);
    const targetHamzaCarrier = softHamzaCarrierVariant(targetNoAl);

    if (studentNorm === targetNorm || studentNoAl === targetNoAl) {
      hasDirectOrNormalizedMatch = true;
      bestSimilarity = 1;
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      break;
    }

    if (studentSoft === targetSoft) {
      hasTaaOnlyMatch = true;
      bestSimilarity = Math.max(bestSimilarity, 0.97);
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      continue;
    }

    if (studentHamzaSoft === targetHamzaSoft || studentHamzaCarrier === targetHamzaCarrier) {
      hasHamzaSeatMatch = true;
      bestSimilarity = Math.max(bestSimilarity, 0.96);
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      continue;
    }

    if (allowFuzzy && areTokensTransposedMatch(studentNoAl, targetNoAl)) {
      hasTransposedWordMatch = true;
      bestSimilarity = Math.max(bestSimilarity, 0.95);
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      continue;
    }

    if (options.isMeaningMode && isConciseVsExpandedMatch(studentNorm, targetNorm)) {
      hasExpandedConceptMatch = true;
      bestSimilarity = Math.max(bestSimilarity, 0.94);
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      continue;
    }

    const charSim = computeStringSimilarity(studentNoAl, targetNoAl);
    const tokenSim = tokenJaccardSimilarity(studentNoAl, targetNoAl);
    const replacedConcept = hasConceptSubstitution(studentNoAl, targetNoAl);
    // High tokenJaccardSimilarity alone must never auto-approve when an essential concept is replaced or missing.
    const combined = options.isMeaningMode && !replacedConcept ? Math.max(charSim, tokenSim) : charSim;
    if (combined > bestSimilarity) {
      bestSimilarity = combined;
      bestCandidateRaw = rawCandidate;
      bestTargetLen = Math.max(studentNoAl.length, targetNoAl.length);
      bestHasReplacedOrMissingConcept = replacedConcept;
    }
  }

  if (hasDirectOrNormalizedMatch) {
    return {
      similarity: 1,
      decision: 'AUTO_CORRECT',
      reason: 'تطابق تام بعد التطبيع القياسي للنص',
      awardedScore: maxPoints,
      needsReview: false,
      matchedAlternateText: bestCandidateRaw,
      hasSemanticConflict: false,
    };
  }

  if (semanticConflict && bestSimilarity < 0.96) {
    return {
      similarity: Number(bestSimilarity.toFixed(3)),
      decision: 'INCORRECT',
      reason: 'اختلاف في النفي أو الأرقام أو المعنى المتضاد — تم إيقاف القبول التلقائي',
      awardedScore: 0,
      needsReview: true,
      matchedAlternateText: null,
      hasSemanticConflict: true,
    };
  }

  if (hasTaaOnlyMatch || hasHamzaSeatMatch || hasTransposedWordMatch || hasExpandedConceptMatch) {
    const reason = hasTaaOnlyMatch
      ? 'تطابق مع اختلاف طفيف في التاء المربوطة/الهاء'
      : hasHamzaSeatMatch
        ? 'تطابق مع اختلاف كرسي الهمزة'
        : hasTransposedWordMatch
          ? 'تطابق الكلمات مع اختلاف ترتيبها'
          : 'تطابق المفهوم الأساسي في الصياغة المختصرة/المطوّلة';
    return {
      similarity: Number(bestSimilarity.toFixed(3)),
      decision: 'SPELL_TOLERANT',
      reason,
      awardedScore: maxPoints,
      needsReview: false,
      matchedAlternateText: bestCandidateRaw,
      hasSemanticConflict: false,
    };
  }

  if (!allowFuzzy) {
    return {
      similarity: Number(bestSimilarity.toFixed(3)),
      decision: 'INCORRECT',
      reason: 'عدم تطابق الإجابة الدقيقة',
      awardedScore: 0,
      needsReview: false,
      matchedAlternateText: null,
      hasSemanticConflict: false,
    };
  }

  // Strict <= 5 char short-word protection + script-aware calibration
  const lang = detectLanguage(`${studentRaw} ${bestCandidateRaw || ''}`);
  const effectiveLen = Math.max(studentNoAl.length, bestTargetLen);
  const highThreshold =
    effectiveLen <= 5
      ? 0.95
      : lang === 'EN'
        ? (effectiveLen <= 10 ? 0.85 : 0.82)
        : (effectiveLen <= 10 ? 0.84 : 0.82);
  const reviewThreshold = effectiveLen <= 5 ? 0.72 : 0.62;

  if (bestSimilarity >= highThreshold && !bestHasReplacedOrMissingConcept) {
    return {
      similarity: Number(bestSimilarity.toFixed(3)),
      decision: 'SPELL_TOLERANT',
      reason: `تطابق إملائي مرن (${lang === 'EN' ? 'إنجليزي' : 'عربي'}) بنسبة ${(bestSimilarity * 100).toFixed(0)}%`,
      awardedScore: maxPoints,
      needsReview: false,
      matchedAlternateText: bestCandidateRaw,
      hasSemanticConflict: false,
    };
  }

  if (bestSimilarity >= reviewThreshold) {
    return {
      similarity: Number(bestSimilarity.toFixed(3)),
      decision: 'NEEDS_TEACHER_REVIEW',
      reason: bestHasReplacedOrMissingConcept
        ? 'يوجد اختلاف أو استبدال في كلمة أساسية من الإجابة — يتطلب مراجعة المعلم'
        : `تشابه قريب (${(bestSimilarity * 100).toFixed(0)}%) يحتاج مراجعة المعلم`,
      awardedScore: 0,
      needsReview: true,
      matchedAlternateText: null,
      hasSemanticConflict: false,
    };
  }

  return {
    similarity: Number(bestSimilarity.toFixed(3)),
    decision: 'INCORRECT',
    reason: 'الإجابة لا تطابق المعيار المعتمد',
    awardedScore: 0,
    needsReview: false,
    matchedAlternateText: null,
    hasSemanticConflict: false,
  };
}

function gradeMeaningWithRubric(
  studentRaw: string,
  expectedCandidates: string[],
  rubricPoints: RubricPoint[],
  maxPoints: number
): GradeAnswerResult {
  const studentNorm = normalizeTextForGrading(studentRaw);
  const allPointLabels = rubricPoints.map(p => p.text).filter(Boolean);
  if (!studentNorm) {
    return {
      originalAnswerText: studentRaw,
      normalizedAnswerText: '',
      selectedIds: null,
      answerPayload: { text: studentRaw },
      similarityScore: 0,
      decision: 'INCORRECT',
      decisionReason: 'إجابة فارغة',
      autoScore: 0,
      awardedScore: 0,
      maxScore: maxPoints,
      needsReview: false,
      matchedAlternateText: null,
      matchedKeywords: [],
      achievedPoints: [],
      missingPoints: allPointLabels,
      hasSemanticConflict: false,
    };
  }

  // 1. Check full direct/alternate matches first (with polarity & numeric guard)
  const direct = compareTextCandidate(studentRaw, expectedCandidates, maxPoints, {
    allowFuzzy: true,
    isMeaningMode: true,
  });
  if (direct.decision === 'AUTO_CORRECT' || direct.decision === 'SPELL_TOLERANT') {
    const matchedKeywords = extractTokens(stripArabicDefiniteArticle(studentNorm)).slice(0, 8);
    return {
      originalAnswerText: studentRaw,
      normalizedAnswerText: studentNorm,
      selectedIds: null,
      answerPayload: { text: studentRaw },
      similarityScore: direct.similarity,
      decision: direct.decision,
      decisionReason: direct.reason,
      autoScore: direct.awardedScore,
      awardedScore: direct.awardedScore,
      maxScore: maxPoints,
      needsReview: false,
      matchedAlternateText: direct.matchedAlternateText,
      matchedKeywords,
      achievedPoints: allPointLabels,
      missingPoints: [],
      hasSemanticConflict: false,
    };
  }

  // 2. Rubric key-point matching (partial credit & explicit breakdown)
  if (rubricPoints.length > 0) {
    const totalWeight = rubricPoints.reduce((acc, pt) => acc + (pt.weight && pt.weight > 0 ? pt.weight : 1), 0);
    let matchedWeight = 0;
    const achievedPoints: string[] = [];
    const missingPoints: string[] = [];
    const matchedKeywords: string[] = [];
    const studentWords = extractTokens(stripArabicDefiniteArticle(studentNorm));
    let anySemanticConflict = direct.hasSemanticConflict;

    for (const point of rubricPoints) {
      const weight = point.weight && point.weight > 0 ? point.weight : 1;
      const pointVariants = [point.text, ...(point.alternates || [])].filter(Boolean);

      let matchedVariant: string | null = null;
      for (const variant of pointVariants) {
        const vNorm = normalizeTextForGrading(variant);
        if (!vNorm) continue;
        if (hasPolarityConflict(studentNorm, vNorm) || hasNumericConflict(studentNorm, vNorm)) {
          anySemanticConflict = true;
          continue;
        }
        const vNoAl = softMissingHamzaVariant(stripArabicDefiniteArticle(vNorm));
        const sNoAl = softMissingHamzaVariant(stripArabicDefiniteArticle(studentNorm));
        if (sNoAl.includes(vNoAl)) {
          matchedVariant = variant;
          break;
        }
        const vWords = extractTokens(vNoAl);
        if (vWords.length > 0) {
          const hitWords = vWords.filter(vw =>
            studentWords.some(sw => {
              const sHamza = softMissingHamzaVariant(sw);
              const vHamza = softMissingHamzaVariant(vw);
              if (softTaaMarbutaVariant(sHamza) === softTaaMarbutaVariant(vHamza)) return true;
              if (Math.max(sHamza.length, vHamza.length) <= 5) return false;
              return computeStringSimilarity(sHamza, vHamza) >= 0.86;
            })
          );
          if (hitWords.length / vWords.length >= 0.75) {
            matchedVariant = variant;
            break;
          }
        }
      }

      if (matchedVariant) {
        matchedWeight += weight;
        achievedPoints.push(point.text);
        matchedKeywords.push(matchedVariant);
      } else {
        missingPoints.push(point.text);
      }
    }

    if (anySemanticConflict && matchedWeight === 0) {
      return {
        originalAnswerText: studentRaw,
        normalizedAnswerText: studentNorm,
        selectedIds: null,
        answerPayload: { text: studentRaw, matchedPoints: achievedPoints },
        similarityScore: direct.similarity,
        decision: 'INCORRECT',
        decisionReason: 'اختلاف في النفي أو المعنى الأساسي — يتطلب مراجعة المعلم',
        autoScore: 0,
        awardedScore: 0,
        maxScore: maxPoints,
        needsReview: true,
        matchedAlternateText: null,
        matchedKeywords,
        achievedPoints,
        missingPoints,
        hasSemanticConflict: true,
      };
    }

    const ratio = totalWeight > 0 ? matchedWeight / totalWeight : 0;
    const partialScore = Number((ratio * maxPoints).toFixed(2));
    if (ratio >= 0.85 && !anySemanticConflict) {
      return {
        originalAnswerText: studentRaw,
        normalizedAnswerText: studentNorm,
        selectedIds: null,
        answerPayload: { text: studentRaw, matchedPoints: achievedPoints },
        similarityScore: Number(Math.max(ratio, direct.similarity).toFixed(3)),
        decision: 'AUTO_CORRECT',
        decisionReason: `استيفاء العناصر الدلالية المطلوبة (${achievedPoints.length}/${rubricPoints.length})`,
        autoScore: partialScore,
        awardedScore: partialScore,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: direct.matchedAlternateText,
        matchedKeywords,
        achievedPoints,
        missingPoints,
        hasSemanticConflict: false,
      };
    }
    if (ratio > 0) {
      return {
        originalAnswerText: studentRaw,
        normalizedAnswerText: studentNorm,
        selectedIds: null,
        answerPayload: { text: studentRaw, matchedPoints: achievedPoints },
        similarityScore: Number(Math.max(ratio, direct.similarity).toFixed(3)),
        decision: 'NEEDS_TEACHER_REVIEW',
        decisionReason: anySemanticConflict
          ? `تعارض جزئي مع استيفاء (${achievedPoints.length}/${rubricPoints.length} نقاط) — بانتظار مراجعة المعلم`
          : `درجة جزئية أولية (${achievedPoints.length}/${rubricPoints.length} نقاط) بانتظار مراجعة المعلم`,
        autoScore: anySemanticConflict ? 0 : partialScore,
        awardedScore: anySemanticConflict ? 0 : partialScore,
        maxScore: maxPoints,
        needsReview: true,
        matchedAlternateText: direct.matchedAlternateText,
        matchedKeywords,
        achievedPoints,
        missingPoints,
        hasSemanticConflict: anySemanticConflict,
      };
    }
  }

  return {
    originalAnswerText: studentRaw,
    normalizedAnswerText: studentNorm,
    selectedIds: null,
    answerPayload: { text: studentRaw },
    similarityScore: direct.similarity,
    decision: direct.decision,
    decisionReason: direct.reason,
    autoScore: direct.awardedScore,
    awardedScore: direct.awardedScore,
    maxScore: maxPoints,
    needsReview: direct.needsReview,
    matchedAlternateText: direct.matchedAlternateText,
    matchedKeywords: [],
    achievedPoints: [],
    missingPoints: allPointLabels,
    hasSemanticConflict: direct.hasSemanticConflict,
  };
}

export function gradeQuestionAnswer(
  question: StoredQuestionRecord,
  options: StoredOptionRecord[],
  key: StoredQuestionKey | null,
  submissionPayload: unknown
): GradeAnswerResult {
  const maxPoints = Number(question.points || 0);
  const qType = question.question_type.toUpperCase();
  const payloadObj: Record<string, unknown> =
    submissionPayload && typeof submissionPayload === 'object' && !Array.isArray(submissionPayload)
      ? (submissionPayload as Record<string, unknown>)
      : {};

  let parsedKey: Record<string, unknown> = {};
  try {
    if (key?.keyJson) parsedKey = JSON.parse(key.keyJson) as Record<string, unknown>;
  } catch {}

  let alternates: string[] = [];
  try {
    if (key?.acceptedAlternatesJson) {
      const parsed = JSON.parse(key.acceptedAlternatesJson);
      if (Array.isArray(parsed)) alternates = parsed.map(String);
    }
  } catch {}

  let rubricPoints: RubricPoint[] = [];
  try {
    if (key?.rubricPointsJson) {
      const parsed = JSON.parse(key.rubricPointsJson);
      if (Array.isArray(parsed)) rubricPoints = parsed as RubricPoint[];
    }
  } catch {}

  // 1. TRUE_FALSE & MCQ (graded strictly by stable optionIds)
  if (qType === 'TRUE_FALSE' || qType === 'MCQ') {
    const selectedIdsRaw = Array.isArray(payloadObj.selectedIds)
      ? payloadObj.selectedIds.map(String)
      : typeof payloadObj.selectedOptionId === 'string' && payloadObj.selectedOptionId
        ? [payloadObj.selectedOptionId]
        : [];
    const validOptionIdSet = new Set(options.map(o => o.id));
    const selectedIds = Array.from(new Set(selectedIdsRaw.filter(id => validOptionIdSet.has(id))));

    const correctOptionIds = Array.isArray(parsedKey.correctOptionIds)
      ? parsedKey.correctOptionIds.map(String)
      : typeof parsedKey.correctOptionId === 'string'
        ? [parsedKey.correctOptionId]
        : [];

    if (selectedIds.length === 0) {
      return {
        originalAnswerText: null,
        normalizedAnswerText: null,
        selectedIds: [],
        answerPayload: { selectedIds: [] },
        similarityScore: 0,
        decision: 'INCORRECT',
        decisionReason: 'لم يحدد الطالب أي خيار',
        autoScore: 0,
        awardedScore: 0,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    const correctSet = new Set(correctOptionIds);
    const exactMatch =
      selectedIds.length === correctSet.size && selectedIds.every(id => correctSet.has(id));

    if (exactMatch) {
      return {
        originalAnswerText: null,
        normalizedAnswerText: null,
        selectedIds,
        answerPayload: { selectedIds },
        similarityScore: 1,
        decision: 'AUTO_CORRECT',
        decisionReason: 'تطابق تام مع الاختيار المعتمد',
        autoScore: maxPoints,
        awardedScore: maxPoints,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    const allowPartial = Boolean(parsedKey.partialCredit) && correctSet.size > 1;
    if (allowPartial) {
      const rightSelected = selectedIds.filter(id => correctSet.has(id)).length;
      const wrongSelected = selectedIds.filter(id => !correctSet.has(id)).length;
      const rawRatio = Math.max(0, (rightSelected - wrongSelected * 0.5) / correctSet.size);
      const score = Number((rawRatio * maxPoints).toFixed(2));
      return {
        originalAnswerText: null,
        normalizedAnswerText: null,
        selectedIds,
        answerPayload: { selectedIds },
        similarityScore: Number(rawRatio.toFixed(3)),
        decision: score > 0 ? 'AUTO_CORRECT' : 'INCORRECT',
        decisionReason: `تصحيح جزئي للاختيار المتعدد (${rightSelected}/${correctSet.size})`,
        autoScore: score,
        awardedScore: score,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    return {
      originalAnswerText: null,
      normalizedAnswerText: null,
      selectedIds,
      answerPayload: { selectedIds },
      similarityScore: 0,
      decision: 'INCORRECT',
      decisionReason: 'اختيار غير مطابق للإجابة الصحيحة',
      autoScore: 0,
      awardedScore: 0,
      maxScore: maxPoints,
      needsReview: false,
      matchedAlternateText: null,
      matchedKeywords: [],
      achievedPoints: [],
      missingPoints: [],
      hasSemanticConflict: false,
    };
  }

  // 2. MATCHING (pair leftId -> rightId)
  if (qType === 'MATCHING') {
    const submittedPairs: Array<{ leftId: string; rightId: string }> = Array.isArray(payloadObj.pairs)
      ? payloadObj.pairs
          .filter((p): p is { leftId: unknown; rightId: unknown } => !!p && typeof p === 'object')
          .map(p => ({ leftId: String(p.leftId || ''), rightId: String(p.rightId || '') }))
      : [];

    const expectedPairs: Record<string, string> =
      parsedKey.pairs && typeof parsedKey.pairs === 'object'
        ? (parsedKey.pairs as Record<string, string>)
        : Object.fromEntries(options.filter(o => o.right_id).map(o => [o.id, o.right_id as string]));

    const expectedKeys = Object.keys(expectedPairs);
    if (expectedKeys.length === 0) {
      return {
        originalAnswerText: null,
        normalizedAnswerText: null,
        selectedIds: null,
        answerPayload: { pairs: submittedPairs },
        similarityScore: 0,
        decision: 'MANUAL_REQUIRED',
        decisionReason: 'لا توجد أزواج مرجعية مضبوطة',
        autoScore: 0,
        awardedScore: 0,
        maxScore: maxPoints,
        needsReview: true,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    let matched = 0;
    const seenLeft = new Set<string>();
    for (const pair of submittedPairs) {
      if (seenLeft.has(pair.leftId)) continue;
      seenLeft.add(pair.leftId);
      if (expectedPairs[pair.leftId] && expectedPairs[pair.leftId] === pair.rightId) {
        matched++;
      }
    }

    const ratio = matched / expectedKeys.length;
    const partialAllowed = parsedKey.partialCredit !== false;
    const score = partialAllowed
      ? Number((ratio * maxPoints).toFixed(2))
      : matched === expectedKeys.length
        ? maxPoints
        : 0;

    return {
      originalAnswerText: null,
      normalizedAnswerText: null,
      selectedIds: null,
      answerPayload: { pairs: submittedPairs, matchedCount: matched, totalCount: expectedKeys.length },
      similarityScore: Number(ratio.toFixed(3)),
      decision: matched === expectedKeys.length ? 'AUTO_CORRECT' : 'INCORRECT',
      decisionReason: `تطابق ${matched} من أصل ${expectedKeys.length} أزواج`,
      autoScore: score,
      awardedScore: score,
      maxScore: maxPoints,
      needsReview: false,
      matchedAlternateText: null,
      matchedKeywords: [],
      achievedPoints: [],
      missingPoints: [],
      hasSemanticConflict: false,
    };
  }

  // 3. ORDERING (orderedIds vs canonical correctOrderIds)
  if (qType === 'ORDERING') {
    const orderedIds = Array.isArray(payloadObj.orderedIds) ? payloadObj.orderedIds.map(String) : [];
    const expectedOrder = Array.isArray(parsedKey.correctOrderIds)
      ? parsedKey.correctOrderIds.map(String)
      : [...options].sort((a, b) => a.sort_order - b.sort_order).map(o => o.id);

    if (expectedOrder.length === 0 || orderedIds.length === 0) {
      return {
        originalAnswerText: null,
        normalizedAnswerText: null,
        selectedIds: orderedIds,
        answerPayload: { orderedIds },
        similarityScore: 0,
        decision: 'INCORRECT',
        decisionReason: 'لم يُرسل ترتيب كامل',
        autoScore: 0,
        awardedScore: 0,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    let exactPositions = 0;
    for (let i = 0; i < expectedOrder.length; i++) {
      if (orderedIds[i] === expectedOrder[i]) exactPositions++;
    }
    const allCorrect =
      orderedIds.length === expectedOrder.length && exactPositions === expectedOrder.length;
    const partialAllowed = Boolean(parsedKey.partialCredit);
    const ratio = exactPositions / expectedOrder.length;
    const score = allCorrect
      ? maxPoints
      : partialAllowed
        ? Number((ratio * maxPoints).toFixed(2))
        : 0;

    return {
      originalAnswerText: null,
      normalizedAnswerText: null,
      selectedIds: orderedIds,
      answerPayload: { orderedIds, exactPositions, totalItems: expectedOrder.length },
      similarityScore: Number(ratio.toFixed(3)),
      decision: allCorrect ? 'AUTO_CORRECT' : 'INCORRECT',
      decisionReason: allCorrect
        ? 'الترتيب صحيح بالكامل'
        : `تطابق ${exactPositions} من أصل ${expectedOrder.length} مواقع`,
      autoScore: score,
      awardedScore: score,
      maxScore: maxPoints,
      needsReview: false,
      matchedAlternateText: null,
      matchedKeywords: [],
      achievedPoints: [],
      missingPoints: [],
      hasSemanticConflict: false,
    };
  }

  // 4. FILL_BLANK (1 or more blanks)
  if (qType === 'FILL_BLANK') {
    const submittedBlanks: string[] = Array.isArray(payloadObj.blanks)
      ? payloadObj.blanks.map(v => String(v ?? ''))
      : typeof payloadObj.text === 'string'
        ? [payloadObj.text]
        : [];

    const expectedBlanks: Array<{ accepted: string[]; allowFuzzy?: boolean }> = Array.isArray(parsedKey.blanks)
      ? parsedKey.blanks.map((b: any) => ({
          accepted: Array.isArray(b?.accepted)
            ? b.accepted.map(String)
            : [String(b?.answer || '')].filter(Boolean),
          allowFuzzy: b?.allowFuzzy !== false,
        }))
      : [
          {
            accepted: [String(parsedKey.correctAnswer || ''), ...alternates].filter(Boolean),
            allowFuzzy: parsedKey.allowFuzzy !== false,
          },
        ];

    const blankCount = Math.max(1, expectedBlanks.length);
    const perBlankPoints = maxPoints / blankCount;
    let totalScore = 0;
    let anyNeedsReview = false;
    let anySemanticConflict = false;
    let simSum = 0;
    const reasons: string[] = [];
    const decisions: AutoDecision[] = [];
    const matchedAlts: string[] = [];

    for (let i = 0; i < blankCount; i++) {
      const studentBlank = submittedBlanks[i] || '';
      const spec = expectedBlanks[i] || { accepted: [], allowFuzzy: true };
      const res = compareTextCandidate(studentBlank, spec.accepted, perBlankPoints, {
        allowFuzzy: spec.allowFuzzy,
      });
      totalScore += res.awardedScore;
      simSum += res.similarity;
      decisions.push(res.decision);
      reasons.push(`#${i + 1}: ${res.reason}`);
      if (res.matchedAlternateText) matchedAlts.push(res.matchedAlternateText);
      if (res.needsReview) anyNeedsReview = true;
      if (res.hasSemanticConflict) anySemanticConflict = true;
    }

    const avgSim = Number((simSum / blankCount).toFixed(3));
    const finalDecision: AutoDecision = anyNeedsReview
      ? 'NEEDS_TEACHER_REVIEW'
      : decisions.every(d => d === 'AUTO_CORRECT')
        ? 'AUTO_CORRECT'
        : decisions.every(d => d === 'AUTO_CORRECT' || d === 'SPELL_TOLERANT')
          ? 'SPELL_TOLERANT'
          : 'INCORRECT';

    const orig = submittedBlanks.join(' | ');
    return {
      originalAnswerText: orig,
      normalizedAnswerText: normalizeTextForGrading(orig),
      selectedIds: null,
      answerPayload: { blanks: submittedBlanks },
      similarityScore: avgSim,
      decision: finalDecision,
      decisionReason: reasons.join('؛ '),
      autoScore: Number(totalScore.toFixed(2)),
      awardedScore: Number(totalScore.toFixed(2)),
      maxScore: maxPoints,
      needsReview: anyNeedsReview,
      matchedAlternateText: matchedAlts.length > 0 ? matchedAlts.join(' | ') : null,
      matchedKeywords: matchedAlts,
      achievedPoints: [],
      missingPoints: [],
      hasSemanticConflict: anySemanticConflict,
    };
  }

  // 5. HISTORY_DATE (strict numeric & era matching; NO fuzzy Levenshtein on wrong years/days!)
  if (qType === 'HISTORY_DATE') {
    const rawText = typeof payloadObj.text === 'string' ? payloadObj.text : '';
    const studentParsed = normalizeHistoryDateToken(rawText);

    if (!studentParsed.asciiDate) {
      return {
        originalAnswerText: rawText,
        normalizedAnswerText: '',
        selectedIds: null,
        answerPayload: { text: rawText },
        similarityScore: 0,
        decision: 'INCORRECT',
        decisionReason: 'إجابة تاريخ فارغة',
        autoScore: 0,
        awardedScore: 0,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: null,
        matchedKeywords: [],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    const candidates = [
      String(parsedKey.correctDate || parsedKey.correctAnswer || ''),
      ...(Array.isArray(parsedKey.acceptedDates) ? parsedKey.acceptedDates.map(String) : []),
      ...alternates,
    ].filter(Boolean);

    let matchedCandidate: string | null = null;
    let eraMismatchReview = false;
    for (const candidate of candidates) {
      const targetParsed = normalizeHistoryDateToken(candidate);
      if (!targetParsed.asciiDate) continue;

      const sameExactParts = studentParsed.asciiDate === targetParsed.asciiDate;
      const sameYearOnly =
        targetParsed.parts.length === 1 &&
        studentParsed.yearNumber !== null &&
        targetParsed.yearNumber === studentParsed.yearNumber;

      if (sameExactParts || sameYearOnly) {
        if (targetParsed.era && studentParsed.era && targetParsed.era !== studentParsed.era) {
          eraMismatchReview = true;
          continue;
        }
        matchedCandidate = candidate;
        break;
      }
    }

    if (matchedCandidate) {
      return {
        originalAnswerText: rawText,
        normalizedAnswerText: studentParsed.asciiDate,
        selectedIds: null,
        answerPayload: { text: rawText, normalizedDate: studentParsed.asciiDate },
        similarityScore: 1,
        decision: 'AUTO_CORRECT',
        decisionReason: 'تطابق التاريخ بعد تطبيع الأرقام والصيغ التاريخية',
        autoScore: maxPoints,
        awardedScore: maxPoints,
        maxScore: maxPoints,
        needsReview: false,
        matchedAlternateText: matchedCandidate,
        matchedKeywords: [studentParsed.asciiDate],
        achievedPoints: [],
        missingPoints: [],
        hasSemanticConflict: false,
      };
    }

    return {
      originalAnswerText: rawText,
      normalizedAnswerText: studentParsed.asciiDate,
      selectedIds: null,
      answerPayload: { text: rawText, normalizedDate: studentParsed.asciiDate },
      similarityScore: eraMismatchReview ? 0.8 : 0,
      decision: eraMismatchReview ? 'NEEDS_TEACHER_REVIEW' : 'INCORRECT',
      decisionReason: eraMismatchReview
        ? 'اختلاف التقويم (هجري/ميلادي) رغم تشابه الرقم — يحتاج مراجعة المعلم'
        : 'التاريخ غير مطابق للإجابة المعتمدة',
      autoScore: 0,
      awardedScore: 0,
      maxScore: maxPoints,
      needsReview: eraMismatchReview,
      matchedAlternateText: null,
      matchedKeywords: [],
      achievedPoints: [],
      missingPoints: [],
      hasSemanticConflict: eraMismatchReview,
    };
  }

  // 6. TRANSLATION, QURAN_MEANING, HADITH_MEANING (Semantic + Rubric + Alternates + Negation Guard)
  const rawText = typeof payloadObj.text === 'string' ? payloadObj.text : '';
  const primaryAnswer = String(parsedKey.correctAnswer || parsedKey.canonicalAnswer || '');
  const expectedList = [
    primaryAnswer,
    ...(Array.isArray(parsedKey.acceptedAnswers) ? parsedKey.acceptedAnswers.map(String) : []),
    ...alternates,
  ].filter(Boolean);

  return gradeMeaningWithRubric(rawText, expectedList, rubricPoints, maxPoints);
}
