import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role } from '../lib/roles';
import {
  authorizeTeacherAccessAnySubjectInGroup,
  authorizeTeacherForSubject,
  getTeacherAssignments,
  isLiveActiveUser,
} from './homeworkAuth';

export interface GradingThresholds {
  id: string;
  name: string;
  excellentMin: number;
  veryGoodMin: number;
  goodMin: number;
  passMin: number;
}

export type GradeTier =
  | 'EXCELLENT'
  | 'VERY_GOOD'
  | 'GOOD'
  | 'PASS'
  | 'WEAK'
  | 'INCOMPLETE_EVALUATION';

export const DEFAULT_GRADING_THRESHOLDS: GradingThresholds = {
  id: 'policy_default',
  name: 'معيار التقييم المعتمد',
  excellentMin: 90,
  veryGoodMin: 80,
  goodMin: 65,
  passMin: 50,
};

export function classifyGradeTier(
  percentage: number | null | undefined,
  thresholds: GradingThresholds = DEFAULT_GRADING_THRESHOLDS
): GradeTier {
  if (percentage === null || percentage === undefined || !Number.isFinite(percentage)) {
    return 'INCOMPLETE_EVALUATION';
  }
  if (percentage >= thresholds.excellentMin) return 'EXCELLENT';
  if (percentage >= thresholds.veryGoodMin) return 'VERY_GOOD';
  if (percentage >= thresholds.goodMin) return 'GOOD';
  if (percentage >= thresholds.passMin) return 'PASS';
  return 'WEAK';
}

export async function loadGradingThresholds(
  db: D1Database,
  groupId?: string | null
): Promise<GradingThresholds> {
  try {
    const row = await db.prepare(
      `SELECT id, name, excellent_min, very_good_min, good_min, pass_min
       FROM grading_policies
       WHERE is_active = 1 AND (group_id = ? OR group_id IS NULL)
       ORDER BY CASE WHEN group_id IS NOT NULL THEN 0 ELSE 1 END, updated_at DESC
       LIMIT 1`
    ).bind(groupId || '').first<{
      id: string;
      name: string;
      excellent_min: number;
      very_good_min: number;
      good_min: number;
      pass_min: number;
    }>();
    if (row) {
      return {
        id: row.id,
        name: row.name,
        excellentMin: Number(row.excellent_min),
        veryGoodMin: Number(row.very_good_min),
        goodMin: Number(row.good_min),
        passMin: Number(row.pass_min),
      };
    }
  } catch {
    // Fallback cleanly if policy table unavailable in minimal test doubles
  }
  return DEFAULT_GRADING_THRESHOLDS;
}

export function resolveStudentRosterStatus(params: {
  progressStatus: string | null;
  hasSubmission: boolean;
  isGraded: boolean;
  needsReview: boolean;
  isReturned: boolean;
  isLate: boolean;
  dueDate: string;
  dueAt: number | null;
  hwStatus: string;
  now: number;
}): string {
  if (params.isReturned || params.progressStatus === 'RETURNED') return 'RETURNED';
  if (params.isGraded || params.progressStatus === 'GRADED') return 'GRADED';
  if (params.needsReview || params.progressStatus === 'NEEDS_REVIEW') return 'NEEDS_REVIEW';
  if (params.hasSubmission || params.progressStatus === 'SUBMITTED' || params.progressStatus === 'PENDING_GRADING') {
    return 'SUBMITTED';
  }
  const dueTs = params.dueAt ?? Date.parse(`${params.dueDate}T23:59:59Z`);
  const isPastDue = (Number.isFinite(dueTs) && params.now > dueTs) || params.hwStatus === 'CLOSED';
  if (isPastDue) return 'MISSED';
  if (params.progressStatus === 'IN_PROGRESS') return 'IN_PROGRESS';
  if (params.progressStatus === 'OPENED') return 'OPENED';
  return 'NOT_STARTED';
}

export async function handleGetTeacherReportsOverview(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'تقارير الواجبات مخصصة للمعلمين المعيّنين فقط.', 403);
  }

  const url = new URL(request.url);
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || '';
  const subjectIdFilter = url.searchParams.get('subjectId')?.trim() || '';
  const homeworkIdFilter = url.searchParams.get('homeworkId')?.trim() || '';
  const fromDate = url.searchParams.get('from')?.trim() || '';
  const toDate = url.searchParams.get('to')?.trim() || '';

  const assignments = await getTeacherAssignments(user, env.DB);
  if (liveUser.role === Role.TEACHER && assignments.length === 0) {
    return jsonResponse({
      success: true,
      thresholds: DEFAULT_GRADING_THRESHOLDS,
      assignments: [],
      overview: {
        publishedHomeworksCount: 0,
        activeStudentsCount: 0,
        expectedSubmissionsDenominator: 0,
        submittedCount: 0,
        submissionRate: null,
        onTimeCount: 0,
        onTimeRate: null,
        lateCount: 0,
        lateRate: null,
        missingCount: 0,
        pendingReviewCount: 0,
        gradedCount: 0,
        averagePercentage: null,
        lessonCompletionRate: null,
      },
      gradeDistribution: [],
      subjectBreakdown: [],
      topStudents: [],
      bottomStudents: [],
      improvedStudents: [],
      decliningStudents: [],
      highMissingStudents: [],
    });
  }

  if (groupIdFilter && subjectIdFilter && liveUser.role === Role.TEACHER) {
    const allowed = assignments.some(
      a => a.groupId === groupIdFilter && a.subjectId.toLowerCase() === subjectIdFilter.toLowerCase()
    );
    if (!allowed) {
      return errorResponse('FORBIDDEN_UNASSIGNED_SUBJECT', 'الشعبة أو المادة خارج نطاق إسنادك.', 403);
    }
  } else if (groupIdFilter && liveUser.role === Role.TEACHER) {
    const ok = await authorizeTeacherAccessAnySubjectInGroup(user, groupIdFilter, env.DB);
    if (!ok) return errorResponse('FORBIDDEN_UNASSIGNED_GROUP', 'هذه الشعبة خارج نطاق إسنادك.', 403);
  }

  const assignedScopeSet = new Set(assignments.map(a => `${a.groupId}::${a.subjectId.toLowerCase()}`));
  const targetGroups = Array.from(
    new Set(
      groupIdFilter
        ? [groupIdFilter]
        : assignments.map(a => a.groupId)
    )
  );

  // Fetch relevant homeworks (v2 + official legacy) within teacher scope
  let hwSql = `
    SELECT h.id, h.group_id, h.subject_id, h.title, h.kind, h.status, h.due_date, h.due_at,
           h.available_from, h.published_version_id, h.homework_mode, h.total_points, h.published_at,
           COALESCE(s.name_ar, h.subject_id) AS subject_name,
           COALESCE(s.color_hex, '#00E5FF') AS color_hex
    FROM homeworks h
    LEFT JOIN subjects s ON s.id = h.subject_id
    WHERE h.status IN ('PUBLISHED', 'CLOSED')
  `;
  const hwBinds: unknown[] = [];
  if (groupIdFilter) {
    hwSql += ` AND h.group_id = ?`;
    hwBinds.push(groupIdFilter);
  }
  if (subjectIdFilter) {
    hwSql += ` AND LOWER(h.subject_id) = ?`;
    hwBinds.push(subjectIdFilter.toLowerCase());
  }
  if (homeworkIdFilter) {
    hwSql += ` AND h.id = ?`;
    hwBinds.push(homeworkIdFilter);
  }
  if (fromDate) {
    hwSql += ` AND h.due_date >= ?`;
    hwBinds.push(fromDate);
  }
  if (toDate) {
    hwSql += ` AND h.due_date <= ?`;
    hwBinds.push(toDate);
  }
  hwSql += ` ORDER BY h.due_date DESC, h.created_at DESC`;

  const now = Date.now();
  const hwRowsRaw = (await env.DB.prepare(hwSql).bind(...hwBinds).all<any>()).results || [];
  const homeworks = hwRowsRaw.filter(h => {
    if (h.available_from && Number(h.available_from) > now) return false;
    if (liveUser.role === Role.TEACHER) {
      return assignedScopeSet.has(`${h.group_id}::${String(h.subject_id).toLowerCase()}`);
    }
    return true;
  });

  const thresholds = await loadGradingThresholds(env.DB, groupIdFilter || targetGroups[0] || null);

  if (homeworks.length === 0) {
    return jsonResponse({
      success: true,
      thresholds,
      assignments,
      overview: {
        publishedHomeworksCount: 0,
        activeStudentsCount: 0,
        expectedSubmissionsDenominator: 0,
        submittedCount: 0,
        submissionRate: null,
        onTimeCount: 0,
        onTimeRate: null,
        lateCount: 0,
        lateRate: null,
        missingCount: 0,
        pendingReviewCount: 0,
        gradedCount: 0,
        gradedDenominator: 0,
        averagePercentage: null,
        totalLessonsExpected: 0,
        totalLessonsCompleted: 0,
        lessonCompletionRate: null,
        lessonProgressDisclaimer:
          'إكمال قراءة الدروس يعبّر عن التفاعل والمشاهدة داخل المنصة ولا يمثل تقييماً للإتقان الأكاديمي.',
      },
      gradeDistribution: [],
      subjectBreakdown: [],
      topStudents: [],
      bottomStudents: [],
      improvedStudents: [],
      decliningStudents: [],
      highMissingStudents: [],
    });
  }

  const hwGroupIds = Array.from(new Set(homeworks.map(h => h.group_id as string)));
  const studentsByGroup = new Map<string, Array<{ id: string; fullName: string }>>();
  for (const gid of hwGroupIds) {
    const sRows = (await env.DB.prepare(
      `SELECT u.id, u.full_name
       FROM group_members gm
       JOIN users u ON u.id = gm.user_id
       WHERE gm.group_id = ?
         AND gm.status = 'ACTIVE'
         AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(u.role) IN ('STUDENT', 'MEMBER')
       ORDER BY u.full_name COLLATE NOCASE ASC`
    ).bind(gid).all<{ id: string; full_name: string }>()).results || [];
    studentsByGroup.set(gid, sRows.map(s => ({ id: s.id, fullName: s.full_name })));
  }

  const hwIds = homeworks.map(h => h.id as string);
  const placeholders = hwIds.map(() => '?').join(',');
  const progressRows = (await env.DB.prepare(
    `SELECT homework_id, student_id, group_id, status, opened_at, first_started_at,
            submitted_at, approved_at, approved_score, max_score, approved_percentage,
            is_late, attempts_used, review_status
     FROM homework_student_progress
     WHERE homework_id IN (${placeholders})`
  ).bind(...hwIds).all<any>()).results || [];

  const progressMap = new Map<string, any>();
  for (const row of progressRows) {
    progressMap.set(`${row.homework_id}::${row.student_id}`, row);
  }

  // Also load lesson progress in the active groups
  const groupPlaceholders = hwGroupIds.map(() => '?').join(',');
  const lessonContentCounts = new Map<string, number>();
  for (const gid of hwGroupIds) {
    const countRow = await env.DB.prepare(
      `SELECT COUNT(*) AS total FROM contents WHERE group_id = ? AND status = 'PUBLISHED'`
    ).bind(gid).first<{ total: number }>();
    lessonContentCounts.set(gid, Number(countRow?.total || 0));
  }
  const lessonProgRows = (await env.DB.prepare(
    `SELECT student_id, group_id, is_completed, progress_percent
     FROM student_content_progress
     WHERE group_id IN (${groupPlaceholders})`
  ).bind(...hwGroupIds).all<any>()).results || [];

  let expectedDenominator = 0;
  let submittedCount = 0;
  let onTimeCount = 0;
  let lateCount = 0;
  let missingCount = 0;
  let pendingReviewCount = 0;
  let gradedCount = 0;
  const gradedPercentages: number[] = [];

  type StudentAgg = {
    studentId: string;
    fullName: string;
    groupId: string;
    assignedCount: number;
    submittedCount: number;
    onTimeCount: number;
    lateCount: number;
    missingCount: number;
    gradedScores: Array<{ dueDate: string; pct: number }>;
    lessonsCompleted: number;
    totalLessons: number;
  };
  const studentAggs = new Map<string, StudentAgg>();
  const subjectStats = new Map<string, {
    subjectId: string;
    subjectName: string;
    colorHex: string;
    homeworksCount: number;
    expected: number;
    submitted: number;
    gradedScores: number[];
  }>();

  for (const hw of homeworks) {
    const roster = studentsByGroup.get(hw.group_id) || [];
    const subjKey = String(hw.subject_id);
    if (!subjectStats.has(subjKey)) {
      subjectStats.set(subjKey, {
        subjectId: subjKey,
        subjectName: hw.subject_name || subjKey,
        colorHex: hw.color_hex || '#00E5FF',
        homeworksCount: 0,
        expected: 0,
        submitted: 0,
        gradedScores: [],
      });
    }
    const subjStat = subjectStats.get(subjKey)!;
    subjStat.homeworksCount++;

    for (const student of roster) {
      expectedDenominator++;
      subjStat.expected++;
      const sKey = `${hw.group_id}::${student.id}`;
      if (!studentAggs.has(sKey)) {
        studentAggs.set(sKey, {
          studentId: student.id,
          fullName: student.fullName,
          groupId: hw.group_id,
          assignedCount: 0,
          submittedCount: 0,
          onTimeCount: 0,
          lateCount: 0,
          missingCount: 0,
          gradedScores: [],
          lessonsCompleted: 0,
          totalLessons: lessonContentCounts.get(hw.group_id) || 0,
        });
      }
      const agg = studentAggs.get(sKey)!;
      agg.assignedCount++;

      const prog = progressMap.get(`${hw.id}::${student.id}`);
      const status = resolveStudentRosterStatus({
        progressStatus: prog?.status ?? null,
        hasSubmission: prog?.submitted_at != null,
        isGraded: prog?.status === 'GRADED' && prog?.approved_percentage != null,
        needsReview: prog?.status === 'NEEDS_REVIEW' || prog?.review_status === 'PENDING_REVIEW',
        isReturned: prog?.status === 'RETURNED',
        isLate: prog?.is_late === 1,
        dueDate: hw.due_date,
        dueAt: hw.due_at ?? null,
        hwStatus: hw.status,
        now,
      });

      const isSubmittedStatus = ['SUBMITTED', 'NEEDS_REVIEW', 'GRADED', 'RETURNED'].includes(status);
      if (isSubmittedStatus) {
        submittedCount++;
        subjStat.submitted++;
        agg.submittedCount++;
        if (prog?.is_late === 1) {
          lateCount++;
          agg.lateCount++;
        } else {
          onTimeCount++;
          agg.onTimeCount++;
        }
      } else if (status === 'MISSED') {
        missingCount++;
        agg.missingCount++;
      }

      if (status === 'SUBMITTED' || status === 'NEEDS_REVIEW') {
        pendingReviewCount++;
      }
      if (prog?.approved_percentage != null && Number.isFinite(Number(prog.approved_percentage))) {
        const pct = Number(prog.approved_percentage);
        gradedCount++;
        gradedPercentages.push(pct);
        subjStat.gradedScores.push(pct);
        agg.gradedScores.push({ dueDate: hw.due_date, pct });
      }
    }
  }

  for (const lp of lessonProgRows) {
    const agg = studentAggs.get(`${lp.group_id}::${lp.student_id}`);
    if (agg && lp.is_completed === 1) {
      agg.lessonsCompleted++;
    }
  }

  const tierBuckets: Record<GradeTier, Array<{ studentId: string; fullName: string; averagePercentage: number | null }>> = {
    EXCELLENT: [],
    VERY_GOOD: [],
    GOOD: [],
    PASS: [],
    WEAK: [],
    INCOMPLETE_EVALUATION: [],
  };

  const studentSummaries = Array.from(studentAggs.values()).map(agg => {
    const avgPct = agg.gradedScores.length > 0
      ? Number((agg.gradedScores.reduce((a, b) => a + b.pct, 0) / agg.gradedScores.length).toFixed(1))
      : null;
    const tier = classifyGradeTier(avgPct, thresholds);
    tierBuckets[tier].push({ studentId: agg.studentId, fullName: agg.fullName, averagePercentage: avgPct });

    // Trend comparison (earliest half vs latest half of graded homeworks)
    const sortedByDate = [...agg.gradedScores].sort((a, b) => a.dueDate.localeCompare(b.dueDate));
    let trendDelta: number | null = null;
    if (sortedByDate.length >= 2) {
      const mid = Math.floor(sortedByDate.length / 2);
      const earlier = sortedByDate.slice(0, mid).reduce((a, b) => a + b.pct, 0) / mid;
      const recent = sortedByDate.slice(mid).reduce((a, b) => a + b.pct, 0) / (sortedByDate.length - mid);
      trendDelta = Number((recent - earlier).toFixed(1));
    }

    const completionRate = agg.assignedCount > 0
      ? Number(((agg.submittedCount / agg.assignedCount) * 100).toFixed(1))
      : null;
    const lessonProgressRate = agg.totalLessons > 0
      ? Number(((agg.lessonsCompleted / agg.totalLessons) * 100).toFixed(1))
      : null;

    return {
      studentId: agg.studentId,
      fullName: agg.fullName,
      groupId: agg.groupId,
      assignedCount: agg.assignedCount,
      submittedCount: agg.submittedCount,
      onTimeCount: agg.onTimeCount,
      lateCount: agg.lateCount,
      missingCount: agg.missingCount,
      gradedCount: agg.gradedScores.length,
      averagePercentage: avgPct,
      completionRate,
      lessonProgressRate,
      gradeTier: tier,
      trendDelta,
    };
  });

  const gradedStudentsOnly = studentSummaries.filter(s => s.averagePercentage !== null);
  const topStudents = [...gradedStudentsOnly]
    .sort((a, b) => (b.averagePercentage! - a.averagePercentage!) || (b.submittedCount - a.submittedCount))
    .slice(0, 5);
  const bottomStudents = [...gradedStudentsOnly]
    .sort((a, b) => (a.averagePercentage! - b.averagePercentage!) || (b.missingCount - a.missingCount))
    .slice(0, 5);
  const improvedStudents = studentSummaries
    .filter(s => s.trendDelta !== null && s.trendDelta >= 5)
    .sort((a, b) => (b.trendDelta! - a.trendDelta!))
    .slice(0, 5);
  const decliningStudents = studentSummaries
    .filter(s => s.trendDelta !== null && s.trendDelta <= -5)
    .sort((a, b) => (a.trendDelta! - b.trendDelta!))
    .slice(0, 5);
  const highMissingStudents = studentSummaries
    .filter(s => s.missingCount > 0)
    .sort((a, b) => (b.missingCount - a.missingCount) || a.fullName.localeCompare(b.fullName))
    .slice(0, 5);

  const totalLessonsExpected = Array.from(studentAggs.values()).reduce((sum, s) => sum + s.totalLessons, 0);
  const totalLessonsCompleted = Array.from(studentAggs.values()).reduce((sum, s) => sum + s.lessonsCompleted, 0);

  const averageGrade = gradedPercentages.length > 0
    ? Number((gradedPercentages.reduce((a, b) => a + b, 0) / gradedPercentages.length).toFixed(1))
    : null;

  return jsonResponse({
    success: true,
    thresholds,
    assignments,
    overview: {
      publishedHomeworksCount: homeworks.length,
      activeStudentsCount: studentAggs.size,
      expectedSubmissionsDenominator: expectedDenominator,
      submittedCount,
      submissionRate: expectedDenominator > 0 ? Number(((submittedCount / expectedDenominator) * 100).toFixed(1)) : null,
      onTimeCount,
      onTimeRate: expectedDenominator > 0 ? Number(((onTimeCount / expectedDenominator) * 100).toFixed(1)) : null,
      lateCount,
      lateRate: expectedDenominator > 0 ? Number(((lateCount / expectedDenominator) * 100).toFixed(1)) : null,
      missingCount,
      pendingReviewCount,
      gradedCount,
      gradedDenominator: gradedPercentages.length,
      averagePercentage: averageGrade,
      totalLessonsExpected,
      totalLessonsCompleted,
      lessonCompletionRate: totalLessonsExpected > 0
        ? Number(((totalLessonsCompleted / totalLessonsExpected) * 100).toFixed(1))
        : null,
      lessonProgressDisclaimer:
        'إكمال قراءة الدروس يعبّر عن التفاعل والمشاهدة داخل المنصة ولا يمثل تقييماً للإتقان الأكاديمي.',
    },
    gradeDistribution: (['EXCELLENT', 'VERY_GOOD', 'GOOD', 'PASS', 'WEAK', 'INCOMPLETE_EVALUATION'] as GradeTier[]).map(tier => ({
      tier,
      count: tierBuckets[tier].length,
      denominator: studentSummaries.length,
      percentage: studentSummaries.length > 0
        ? Number(((tierBuckets[tier].length / studentSummaries.length) * 100).toFixed(1))
        : null,
      students: tierBuckets[tier],
    })),
    subjectBreakdown: Array.from(subjectStats.values()).map(s => ({
      subjectId: s.subjectId,
      subjectName: s.subjectName,
      colorHex: s.colorHex,
      homeworksCount: s.homeworksCount,
      expectedDenominator: s.expected,
      submittedNumerator: s.submitted,
      gradedCount: s.gradedScores.length,
      submissionRate: s.expected > 0 ? Number(((s.submitted / s.expected) * 100).toFixed(1)) : null,
      averagePercentage: s.gradedScores.length > 0
        ? Number((s.gradedScores.reduce((a, b) => a + b, 0) / s.gradedScores.length).toFixed(1))
        : null,
    })),
    topStudents,
    bottomStudents,
    improvedStudents,
    decliningStudents,
    highMissingStudents,
  });
}

export async function handleGetTeacherHomeworkAnalytics(
  homeworkId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const hw = await env.DB.prepare(
    `SELECT h.id, h.group_id, h.subject_id, h.title, h.kind, h.status, h.due_date, h.due_at,
            h.total_points, h.published_version_id
     FROM homeworks h WHERE h.id = ? LIMIT 1`
  ).bind(homeworkId).first<{
    id: string;
    group_id: string;
    subject_id: string;
    title: string;
    kind: string;
    status: string;
    due_date: string;
    due_at: number | null;
    total_points: number;
    published_version_id: string | null;
  }>();

  if (!hw) return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب غير موجود', 404);

  const auth = await authorizeTeacherForSubject(user, hw.group_id, hw.subject_id, env.DB, {
    allowAdminOverride: true,
    auditAction: 'ADMIN_VIEW_HOMEWORK_ANALYTICS',
    targetId: homeworkId,
  });
  if (!auth.authorized) return auth.response!;

  let thresholds = await loadGradingThresholds(env.DB, hw.group_id);
  let gradingPolicySource: 'VERSION_SNAPSHOT' | 'LEGACY_INCOMPLETE_FALLBACK' | 'ACTIVE_POLICY' = 'ACTIVE_POLICY';
  let snapshotCompleteness: 'COMPLETE' | 'LEGACY_INCOMPLETE' | 'UNVERSIONED_LEGACY' = hw.published_version_id
    ? 'LEGACY_INCOMPLETE'
    : 'UNVERSIONED_LEGACY';
  let versionNumber: number | null = null;
  if (hw.published_version_id) {
    const ver = await env.DB.prepare(
      `SELECT version_number, grading_policy_snapshot_json, snapshot_completeness
       FROM homework_versions WHERE id = ? LIMIT 1`
    ).bind(hw.published_version_id).first<{
      version_number: number | null;
      grading_policy_snapshot_json: string | null;
      snapshot_completeness?: string | null;
    }>();
    if (ver?.version_number != null) versionNumber = Number(ver.version_number);
    if (ver?.grading_policy_snapshot_json) {
      const snapPolicy = JSON.parse(ver.grading_policy_snapshot_json) as Partial<GradingThresholds>;
      if (
        typeof snapPolicy.excellentMin === 'number' &&
        typeof snapPolicy.veryGoodMin === 'number' &&
        typeof snapPolicy.goodMin === 'number' &&
        typeof snapPolicy.passMin === 'number'
      ) {
        thresholds = {
          id: String(snapPolicy.id || 'snapshot'),
          name: String(snapPolicy.name || DEFAULT_GRADING_THRESHOLDS.name),
          excellentMin: Number(snapPolicy.excellentMin),
          veryGoodMin: Number(snapPolicy.veryGoodMin),
          goodMin: Number(snapPolicy.goodMin),
          passMin: Number(snapPolicy.passMin),
        };
        gradingPolicySource = 'VERSION_SNAPSHOT';
        snapshotCompleteness = ver.snapshot_completeness === 'LEGACY_INCOMPLETE' ? 'LEGACY_INCOMPLETE' : 'COMPLETE';
      }
    } else if (ver) {
      gradingPolicySource = 'LEGACY_INCOMPLETE_FALLBACK';
      snapshotCompleteness = 'LEGACY_INCOMPLETE';
    }
  }
  const roster = (await env.DB.prepare(
    `SELECT u.id, u.full_name
     FROM group_members gm
     JOIN users u ON u.id = gm.user_id
     WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
       AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
       AND UPPER(u.role) IN ('STUDENT', 'MEMBER')
     ORDER BY u.full_name COLLATE NOCASE ASC`
  ).bind(hw.group_id).all<{ id: string; full_name: string }>()).results || [];

  const progressRows = (await env.DB.prepare(
    `SELECT student_id, status, opened_at, first_started_at, submitted_at, approved_percentage, is_late, review_status
     FROM homework_student_progress WHERE homework_id = ?`
  ).bind(homeworkId).all<any>()).results || [];
  const progByStudent = new Map(progressRows.map(p => [p.student_id, p]));

  const statusCounts: Record<string, number> = {
    NOT_STARTED: 0,
    OPENED: 0,
    IN_PROGRESS: 0,
    SUBMITTED: 0,
    NEEDS_REVIEW: 0,
    GRADED: 0,
    RETURNED: 0,
    MISSED: 0,
  };
  const gradedPercentages: number[] = [];
  const now = Date.now();
  let lateCount = 0;

  for (const s of roster) {
    const p = progByStudent.get(s.id);
    const st = resolveStudentRosterStatus({
      progressStatus: p?.status ?? null,
      hasSubmission: p?.submitted_at != null,
      isGraded: p?.status === 'GRADED' && p?.approved_percentage != null,
      needsReview: p?.status === 'NEEDS_REVIEW' || p?.review_status === 'PENDING_REVIEW',
      isReturned: p?.status === 'RETURNED',
      isLate: p?.is_late === 1,
      dueDate: hw.due_date,
      dueAt: hw.due_at ?? null,
      hwStatus: hw.status,
      now,
    });
    statusCounts[st] = (statusCounts[st] || 0) + 1;
    if (p?.is_late === 1 && p?.submitted_at != null) lateCount++;
    if (p?.approved_percentage != null && Number.isFinite(Number(p.approved_percentage))) {
      gradedPercentages.push(Number(p.approved_percentage));
    }
  }

  // Question-level analytics for active version of interactive / hybrid homeworks
  const questions = (await env.DB.prepare(
    `SELECT id, sort_order, question_type, prompt_text, points
     FROM homework_questions
     WHERE homework_id = ? AND (? IS NULL OR version_id = ?)
     ORDER BY sort_order ASC`
  ).bind(homeworkId, hw.published_version_id ?? null, hw.published_version_id ?? null).all<any>()).results || [];

  const answerRows = (await env.DB.prepare(
    `SELECT ha.question_id, ha.awarded_score, ha.max_score, ha.auto_decision, ha.original_answer_text, ha.needs_review
     FROM homework_answers ha
     JOIN homework_attempts att ON att.id = ha.attempt_id
     WHERE att.homework_id = ? AND att.status != 'IN_PROGRESS'`
  ).bind(homeworkId).all<any>()).results || [];

  const answersByQuestion = new Map<string, any[]>();
  for (const ans of answerRows) {
    if (!answersByQuestion.has(ans.question_id)) answersByQuestion.set(ans.question_id, []);
    answersByQuestion.get(ans.question_id)!.push(ans);
  }

  const questionAnalytics = questions.map(q => {
    const qAnswers = answersByQuestion.get(q.id) || [];
    const totalAttempts = qAnswers.length;
    const correctCount = qAnswers.filter(a => Number(a.awarded_score || 0) >= Number(a.max_score || q.points || 1) - 0.01).length;
    const wrongCount = qAnswers.filter(a => Number(a.awarded_score || 0) <= 0.01 && a.needs_review !== 1).length;
    const needsReviewCount = qAnswers.filter(a => a.needs_review === 1).length;
    const avgScorePct = totalAttempts > 0
      ? Number(((qAnswers.reduce((s, a) => s + (Number(a.max_score || q.points || 1) > 0 ? Number(a.awarded_score || 0) / Number(a.max_score || q.points || 1) : 0), 0) / totalAttempts) * 100).toFixed(1))
      : null;

    return {
      questionId: q.id,
      sortOrder: q.sort_order,
      questionType: q.question_type,
      promptText: q.prompt_text,
      points: Number(q.points),
      responsesCount: totalAttempts,
      correctCount,
      wrongCount,
      needsReviewCount,
      correctRate: totalAttempts > 0 ? Number(((correctCount / totalAttempts) * 100).toFixed(1)) : null,
      averageScorePercentage: avgScorePct,
    };
  });

  const submittedTotal = (statusCounts.SUBMITTED || 0) + (statusCounts.NEEDS_REVIEW || 0) + (statusCounts.GRADED || 0) + (statusCounts.RETURNED || 0);
  const averagePct = gradedPercentages.length > 0
    ? Number((gradedPercentages.reduce((a, b) => a + b, 0) / gradedPercentages.length).toFixed(1))
    : null;

  return jsonResponse({
    success: true,
    homework: {
      id: hw.id,
      groupId: hw.group_id,
      subjectId: hw.subject_id,
      title: hw.title,
      kind: hw.kind,
      status: hw.status,
      dueDate: hw.due_date,
      totalPoints: Number(hw.total_points || 0),
      publishedVersionId: hw.published_version_id ?? null,
      versionNumber,
      snapshotCompleteness,
    },
    thresholds,
    gradingPolicySource,
    summary: {
      totalStudents: roster.length,
      expectedDenominator: roster.length,
      submittedCount: submittedTotal,
      submissionRate: roster.length > 0 ? Number(((submittedTotal / roster.length) * 100).toFixed(1)) : null,
      lateCount,
      missingCount: statusCounts.MISSED || 0,
      pendingReviewCount: (statusCounts.SUBMITTED || 0) + (statusCounts.NEEDS_REVIEW || 0),
      gradedCount: gradedPercentages.length,
      gradedDenominator: gradedPercentages.length,
      averagePercentage: averagePct,
      minPercentage: gradedPercentages.length > 0 ? Math.min(...gradedPercentages) : null,
      maxPercentage: gradedPercentages.length > 0 ? Math.max(...gradedPercentages) : null,
    },
    statusFunnel: statusCounts,
    questionAnalytics,
  });
}

export async function handleGetTeacherStudentsTable(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'جدول أداء الطلبة مخصص للمعلمين المعيّنين فقط.', 403);
  }

  const url = new URL(request.url);
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || '';
  const subjectIdFilter = url.searchParams.get('subjectId')?.trim() || '';
  const statusFilter = url.searchParams.get('status')?.trim().toUpperCase() || '';
  const gradeTierFilter = url.searchParams.get('gradeTier')?.trim().toUpperCase() || '';
  const query = url.searchParams.get('q')?.trim().toLowerCase() || '';
  const sortBy = url.searchParams.get('sortBy')?.trim() || 'averagePercentage';
  const sortDir = url.searchParams.get('sortDir')?.trim().toLowerCase() === 'asc' ? 'asc' : 'desc';
  const page = Math.max(1, parseInt(url.searchParams.get('page') || '1', 10) || 1);
  const pageSize = Math.min(50, Math.max(5, parseInt(url.searchParams.get('pageSize') || '10', 10) || 10));

  const assignments = await getTeacherAssignments(user, env.DB);
  if (groupIdFilter && liveUser.role === Role.TEACHER) {
    const ok = await authorizeTeacherAccessAnySubjectInGroup(user, groupIdFilter, env.DB);
    if (!ok) return errorResponse('FORBIDDEN_UNASSIGNED_GROUP', 'هذه الشعبة خارج نطاق إسنادك.', 403);
  }

  const assignedScopeSet = new Set(assignments.map(a => `${a.groupId}::${a.subjectId.toLowerCase()}`));
  let hwSql = `
    SELECT id, group_id, subject_id, due_date, due_at, available_from, status
    FROM homeworks
    WHERE status IN ('PUBLISHED', 'CLOSED')
  `;
  const hwBinds: unknown[] = [];
  if (groupIdFilter) {
    hwSql += ` AND group_id = ?`;
    hwBinds.push(groupIdFilter);
  }
  if (subjectIdFilter) {
    hwSql += ` AND LOWER(subject_id) = ?`;
    hwBinds.push(subjectIdFilter.toLowerCase());
  }
  const nowTable = Date.now();
  const rawHomeworks = (await env.DB.prepare(hwSql).bind(...hwBinds).all<any>()).results || [];
  const homeworks = rawHomeworks.filter(h => {
    if (h.available_from && Number(h.available_from) > nowTable) return false;
    if (liveUser.role === Role.TEACHER) {
      return assignedScopeSet.has(`${h.group_id}::${String(h.subject_id).toLowerCase()}`);
    }
    return true;
  });

  const targetGroupIds = Array.from(
    new Set(
      groupIdFilter
        ? [groupIdFilter]
        : homeworks.length > 0
          ? homeworks.map(h => h.group_id as string)
          : assignments.map(a => a.groupId)
    )
  );

  if (targetGroupIds.length === 0) {
    return jsonResponse({
      success: true,
      page,
      pageSize,
      totalCount: 0,
      totalPages: 0,
      rows: [],
      thresholds: DEFAULT_GRADING_THRESHOLDS,
    });
  }

  const thresholds = await loadGradingThresholds(env.DB, targetGroupIds[0]);

  const students: Array<{ id: string; full_name: string; group_id: string; group_name: string }> = [];
  for (const gid of targetGroupIds) {
    const res = (await env.DB.prepare(
      `SELECT u.id, u.full_name, gm.group_id, COALESCE(g.name, gm.group_id) AS group_name
       FROM group_members gm
       JOIN users u ON u.id = gm.user_id
       LEFT JOIN groups g ON g.id = gm.group_id
       WHERE gm.group_id = ? AND gm.status = 'ACTIVE'
         AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(u.role) IN ('STUDENT', 'MEMBER')`
    ).bind(gid).all<any>()).results || [];
    students.push(...res);
  }

  const hwIds = homeworks.map(h => h.id as string);
  const progressMap = new Map<string, any>();
  if (hwIds.length > 0) {
    const ph = hwIds.map(() => '?').join(',');
    const progRows = (await env.DB.prepare(
      `SELECT homework_id, student_id, status, submitted_at, approved_percentage, is_late, review_status
       FROM homework_student_progress WHERE homework_id IN (${ph})`
    ).bind(...hwIds).all<any>()).results || [];
    for (const p of progRows) progressMap.set(`${p.homework_id}::${p.student_id}`, p);
  }

  const lessonCounts = new Map<string, number>();
  const lessonDoneMap = new Map<string, number>();
  for (const gid of targetGroupIds) {
    const cRow = await env.DB.prepare(
      `SELECT COUNT(*) AS cnt FROM contents WHERE group_id = ? AND status = 'PUBLISHED'`
    ).bind(gid).first<{ cnt: number }>();
    lessonCounts.set(gid, Number(cRow?.cnt || 0));

    const lp = (await env.DB.prepare(
      `SELECT student_id, COUNT(*) AS done_cnt
       FROM student_content_progress WHERE group_id = ? AND is_completed = 1
       GROUP BY student_id`
    ).bind(gid).all<{ student_id: string; done_cnt: number }>()).results || [];
    for (const r of lp) lessonDoneMap.set(`${gid}::${r.student_id}`, Number(r.done_cnt || 0));
  }

  const now = Date.now();
  let rows = students.map(s => {
    const groupHomeworks = homeworks.filter(h => h.group_id === s.group_id);
    let submitted = 0;
    let onTime = 0;
    let late = 0;
    let missing = 0;
    let pendingReview = 0;
    const scores: number[] = [];

    for (const hw of groupHomeworks) {
      const p = progressMap.get(`${hw.id}::${s.id}`);
      const st = resolveStudentRosterStatus({
        progressStatus: p?.status ?? null,
        hasSubmission: p?.submitted_at != null,
        isGraded: p?.status === 'GRADED' && p?.approved_percentage != null,
        needsReview: p?.status === 'NEEDS_REVIEW' || p?.review_status === 'PENDING_REVIEW',
        isReturned: p?.status === 'RETURNED',
        isLate: p?.is_late === 1,
        dueDate: hw.due_date,
        dueAt: hw.due_at ?? null,
        hwStatus: hw.status,
        now,
      });

      if (['SUBMITTED', 'NEEDS_REVIEW', 'GRADED', 'RETURNED'].includes(st)) {
        submitted++;
        if (p?.is_late === 1) late++;
        else onTime++;
      } else if (st === 'MISSED') {
        missing++;
      }
      if (st === 'SUBMITTED' || st === 'NEEDS_REVIEW') pendingReview++;
      if (p?.approved_percentage != null && Number.isFinite(Number(p.approved_percentage))) {
        scores.push(Number(p.approved_percentage));
      }
    }

    const assigned = groupHomeworks.length;
    const averagePercentage = scores.length > 0
      ? Number((scores.reduce((a, b) => a + b, 0) / scores.length).toFixed(1))
      : null;
    const completionRate = assigned > 0 ? Number(((submitted / assigned) * 100).toFixed(1)) : null;
    const gradeTier = classifyGradeTier(averagePercentage, thresholds);
    const totalLessons = lessonCounts.get(s.group_id) || 0;
    const completedLessons = lessonDoneMap.get(`${s.group_id}::${s.id}`) || 0;
    const lessonProgressRate = totalLessons > 0 ? Number(((completedLessons / totalLessons) * 100).toFixed(1)) : null;

    return {
      studentId: s.id,
      fullName: s.full_name,
      groupId: s.group_id,
      groupName: s.group_name,
      assignedCount: assigned,
      submittedCount: submitted,
      onTimeCount: onTime,
      lateCount: late,
      missingCount: missing,
      pendingReviewCount: pendingReview,
      gradedCount: scores.length,
      completionRate,
      averagePercentage,
      gradeTier,
      lessonsCompletedCount: completedLessons,
      totalLessonsCount: totalLessons,
      lessonProgressRate,
    };
  });

  if (query) {
    rows = rows.filter(r => r.fullName.toLowerCase().includes(query));
  }
  if (gradeTierFilter && gradeTierFilter !== 'ALL') {
    rows = rows.filter(r => r.gradeTier === gradeTierFilter);
  }
  if (statusFilter && statusFilter !== 'ALL') {
    if (statusFilter === 'MISSING') rows = rows.filter(r => r.missingCount > 0);
    else if (statusFilter === 'PENDING_REVIEW') rows = rows.filter(r => r.pendingReviewCount > 0);
    else if (statusFilter === 'LATE') rows = rows.filter(r => r.lateCount > 0);
    else if (statusFilter === 'COMPLETED_ALL') rows = rows.filter(r => r.assignedCount > 0 && r.submittedCount === r.assignedCount);
  }

  rows.sort((a, b) => {
    const dir = sortDir === 'asc' ? 1 : -1;
    switch (sortBy) {
      case 'fullName':
        return a.fullName.localeCompare(b.fullName, 'ar') * dir;
      case 'completionRate':
        return ((a.completionRate ?? -1) - (b.completionRate ?? -1)) * dir;
      case 'submittedCount':
        return (a.submittedCount - b.submittedCount) * dir;
      case 'missingCount':
        return (a.missingCount - b.missingCount) * dir;
      case 'lateCount':
        return (a.lateCount - b.lateCount) * dir;
      case 'lessonProgressRate':
        return ((a.lessonProgressRate ?? -1) - (b.lessonProgressRate ?? -1)) * dir;
      case 'averagePercentage':
      default: {
        const av = a.averagePercentage ?? -1;
        const bv = b.averagePercentage ?? -1;
        if (av === bv) return a.fullName.localeCompare(b.fullName, 'ar');
        return (av - bv) * dir;
      }
    }
  });

  const totalCount = rows.length;
  const totalPages = Math.max(1, Math.ceil(totalCount / pageSize));
  const clampedPage = Math.min(page, totalPages);
  const start = (clampedPage - 1) * pageSize;
  const pagedRows = rows.slice(start, start + pageSize);

  return jsonResponse({
    success: true,
    page: clampedPage,
    pageSize,
    totalCount,
    totalPages,
    thresholds,
    rows: pagedRows,
  });
}

export async function handleGetGradingPolicies(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'سياسات التقدير مخصصة للمعلمين والإدارة فقط.', 403);
  }

  const url = new URL(request.url);
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || '';

  if (groupIdFilter && liveUser.role === Role.TEACHER) {
    const allowed = await authorizeTeacherAccessAnySubjectInGroup(user, groupIdFilter, env.DB);
    if (!allowed) {
      return errorResponse('FORBIDDEN_UNASSIGNED_GROUP', 'هذه الشعبة خارج نطاق إسنادك.', 403);
    }
  }

  const assignedGroups = new Set((await getTeacherAssignments(user, env.DB)).map(a => a.groupId));
  let rows: any[] = [];
  try {
    rows = (await env.DB.prepare(
      `SELECT id, group_id, name, excellent_min, very_good_min, good_min, pass_min,
              is_active, created_by, created_at, updated_at
       FROM grading_policies
       ORDER BY is_active DESC, updated_at DESC`
    ).all<any>()).results || [];
  } catch {
    rows = [];
  }

  const filtered = rows.filter(r => {
    if (groupIdFilter && r.group_id && r.group_id !== groupIdFilter) return false;
    if (liveUser.role === Role.TEACHER && r.group_id && !assignedGroups.has(r.group_id)) return false;
    return true;
  });

  const policies = filtered.map(r => ({
    id: r.id,
    groupId: r.group_id ?? null,
    name: r.name,
    excellentMin: Number(r.excellent_min),
    veryGoodMin: Number(r.very_good_min),
    goodMin: Number(r.good_min),
    passMin: Number(r.pass_min),
    isActive: r.is_active === 1,
    createdBy: r.created_by ?? null,
    createdAt: Number(r.created_at ?? 0),
    updatedAt: Number(r.updated_at ?? 0),
  }));

  const activePolicy = await loadGradingThresholds(env.DB, groupIdFilter || null);
  return jsonResponse({
    success: true,
    activePolicy,
    policies,
  });
}

export async function handleUpsertGradingPolicy(
  policyId: string | null,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role === Role.STUDENT || liveUser.role === Role.MODERATOR) {
    return errorResponse('FORBIDDEN_TEACHER_ONLY', 'تعديل معايير التقييم مخصص للمعلمين والإدارة فقط.', 403);
  }

  let body: {
    groupId?: string | null;
    name?: string;
    excellentMin?: number;
    veryGoodMin?: number;
    goodMin?: number;
    passMin?: number;
    isActive?: boolean;
  } = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة بيانات سياسة التقدير غير صالحة.');
  }

  const targetGroupId = body.groupId ? String(body.groupId).trim() : null;
  if (!targetGroupId) {
    if (liveUser.role !== Role.ADMIN && liveUser.role !== Role.SYSTEM_OWNER) {
      return errorResponse(
        'FORBIDDEN_ADMIN_ONLY',
        'سياسة التقدير العامة على مستوى المدرسة تتطلب صلاحية الإدارة، بينما يمكن للمعلم تخصيص شعبته.',
        403
      );
    }
  } else if (liveUser.role === Role.TEACHER) {
    const allowed = await authorizeTeacherAccessAnySubjectInGroup(user, targetGroupId, env.DB);
    if (!allowed) {
      return errorResponse('FORBIDDEN_UNASSIGNED_GROUP', 'هذه الشعبة خارج نطاق إسنادك.', 403);
    }
  }

  const name = typeof body.name === 'string' && body.name.trim()
    ? body.name.trim()
    : DEFAULT_GRADING_THRESHOLDS.name;
  const excellentMin = Number(body.excellentMin);
  const veryGoodMin = Number(body.veryGoodMin);
  const goodMin = Number(body.goodMin);
  const passMin = Number(body.passMin);

  if (
    !Number.isFinite(excellentMin) ||
    !Number.isFinite(veryGoodMin) ||
    !Number.isFinite(goodMin) ||
    !Number.isFinite(passMin) ||
    excellentMin > 100 ||
    passMin <= 0 ||
    !(excellentMin > veryGoodMin && veryGoodMin > goodMin && goodMin > passMin)
  ) {
    return errorResponse(
      'INVALID_GRADING_THRESHOLDS',
      'يجب أن تكون حدود التقديرات متدرجة تنازلياً بدقة: ممتاز > جيد جداً > جيد > مقبول ضمن (1..100).',
      422
    );
  }

  const now = Date.now();
  const isActive = body.isActive === false ? 0 : 1;
  const id = policyId?.trim() || generateId('gpol');

  if (isActive === 1) {
    if (targetGroupId) {
      await env.DB.prepare(
        `UPDATE grading_policies SET is_active = 0, updated_at = ? WHERE group_id = ? AND id != ?`
      ).bind(now, targetGroupId, id).run();
    } else {
      await env.DB.prepare(
        `UPDATE grading_policies SET is_active = 0, updated_at = ? WHERE group_id IS NULL AND id != ?`
      ).bind(now, id).run();
    }
  }

  const existing = policyId
    ? await env.DB.prepare(`SELECT id FROM grading_policies WHERE id = ? LIMIT 1`).bind(id).first()
    : null;

  if (existing) {
    await env.DB.prepare(
      `UPDATE grading_policies
       SET group_id = ?, name = ?, excellent_min = ?, very_good_min = ?,
           good_min = ?, pass_min = ?, is_active = ?, updated_at = ?
       WHERE id = ?`
    ).bind(
      targetGroupId,
      name,
      excellentMin,
      veryGoodMin,
      goodMin,
      passMin,
      isActive,
      now,
      id
    ).run();
  } else {
    await env.DB.prepare(
      `INSERT INTO grading_policies (
         id, group_id, name, excellent_min, very_good_min, good_min, pass_min,
         is_active, created_by, created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      id,
      targetGroupId,
      name,
      excellentMin,
      veryGoodMin,
      goodMin,
      passMin,
      isActive,
      user.userId,
      now,
      now
    ).run();
  }

  // Note: Existing homework_versions keep their own snapshotted grading_policy_snapshot_json untouched.
  return jsonResponse({
    success: true,
    policy: {
      id,
      groupId: targetGroupId,
      name,
      excellentMin,
      veryGoodMin,
      goodMin,
      passMin,
      isActive: isActive === 1,
      updatedAt: now,
    },
    message: 'تم حفظ سياسة التقديرات مع الحفاظ على لقطات الواجبات المنشورة سابقاً.',
  }, existing ? 200 : 201);
}
