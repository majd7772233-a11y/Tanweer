# منظومة الواجبات والتقييمات والتقارير الشاملة — Tanweer Homework System v2

يوثّق هذا الدليل الهندسي التصميم الكامل لنظام الواجبات والتقييمات الذكية (Homework System v2) في تطبيق **تنوير** وخادم **Cloudflare Workers + D1**.

---

## 1. المعمارية العامة والفصل بين الأدوار
- **القاعدة الأساسية:** إنشاء الواجبات ونشرها وتعديلها ومراجعة تسليماتها وإصدار التقارير مقصور حصراً على **الأستاذ المعتمد (`TEACHER`)** المرتبط بالشعبة والمادة عبر جدول `teacher_assignments(teacher_id, group_id, subject_id)` أو **المشرف الأعلى (`ADMIN`)** ضمن سجل تدقيق (`audit_logs`).
- يُمنع **الطلاب (`STUDENT`)** و**مشرفو المجموعات (`MODERATOR`)** منعاً باتاً من إنشاء أو نشر أو تعديل أو حذف الواجبات سواء على الخادم (`403 Forbidden`) أو في واجهة Android (`Permission.CREATE_HOMEWORK`, `HomeworkOwnershipPolicy.canCreateHomework`).
- تم إخفاء زر إضافة واجب كلياً عن الطالب في شاشة الواجبات (`HomeworkStudentScreen`) وفي شاشة إضافة اليوم بالتقويم (`CalendarAddActionSheet`).

## 2. التكليفات والربط بالخادم (`teacher_assignments`)
- لا يظهر للأستاذ في محرر الواجب (`HomeworkComposerScreen`) أو لوحة التقارير (`HomeworkReportsScreen`) سوى الشعب والمواد المسندة له فعلياً في `teacher_assignments` مع عضوية نشطة في `group_members`.
- تتطابق فلاتر المواد في واجهة الطالب (`student_subject_filter_row`) ديناميكياً مع المواد التي تحتوي فعلاً على واجبات منشورة في شعبته (`subjectFilters` من `/api/v2/student/homeworks`).

## 3. أنواع الواجبات وأنماط الأسئلة المقيدة بالمادة
### الأنواع الأربعة (`HomeworkV2Kind`)
1. **`INTERACTIVE`** — واجب تفاعلي إلكتروني.
2. **`IMAGE`** — مهمة بصور/أسئلة مع تسليم.
3. **`NOTEBOOK`** — حل في الدفتر ورفع صور متعددة الصفحات لمراجعة المعلم.
4. **`HYBRID`** — واجب هجين يجمع الأسئلة التفاعلية ورفع صور الحل.

### أنماط الأسئلة التسعة (`HomeworkV2QuestionType`)
- **عامة لجميع المواد:** `TRUE_FALSE`, `FILL_BLANK`, `MCQ` (اختيار وحيد/متعدد), `MATCHING`, `ORDERING`.
- **خاصة بمواد محددة (`SubjectAllowedQuestionTypesPolicy`):**
  - `TRANSLATION`: لمادة اللغة الإنجليزية (`english`).
  - `HISTORY_DATE`: لمواد التاريخ والجغرافيا والاجتماعيات (`history`, `geography`, `social`).
  - `QURAN_MEANING`: لمادة القرآن الكريم (`quran`).
  - `HADITH_MEANING`: لمادة التربية الإسلامية (`islamic`).
- يتم التحقق من التوافق في كل من واجهة المحرر على Android وفي خادم Cloudflare Worker عند الإنشاء والتعديل.

## 4. إدارة النسخ والمحرر الموحد (`homework_versions`)
- استُبدل محرر الواجبات المكرر بمحرر موحد متعدد الخطوات (`HomeworkComposerScreen`) متاح من مركز المعلم وشاشة الواجبات والتقويم.
- الحالات المعتمدة: `DRAFT` -> `PUBLISHED` -> `CLOSED` -> `ARCHIVED`.
- إذا قام المعلم بتعديل واجب `PUBLISHED` بعد وجود محاولات أو تسليمات للطلاب، ينشئ الخادم تلقائياً نسخة جديدة غير قابلة للتعديل (`homework_versions`) لحماية محاولات ودرجات الطلاب السابقة من التغيير بأثر رجعي.

## 5. العشوائية المحددة ومنع الغش (`homeworkShuffle.ts`)
- تُولَّد ترتيبات الأسئلة والخيارات وأزواج التوصيل وعناصر الترتيب بصورة حتمية مرتبطة بـ `attempt.id` و`shuffleSeed` المخزنة في `homework_attempts`.
- استئناف المحاولة (`resumed = true`) يحفظ نفس الترتيب دون إعادة خلط.
- جميع نقاط نهاية الطالب وقاعدة بيانات Room المحلية (`cached_homeworks_v2`, `homework_attempt_drafts`) معقمة بالكامل ولا تحتوي على `answerKey` أو `rubricPoints` قبل تسليم وإغلاق الواجب.

## 6. محرك التصحيح الذكي (`homeworkGrading.ts`)
- يطبّع النصوص العربية والإنجليزية (إزالة التشكيل، توحيد الألف/التاء/الأرقام، إزالة علامات الترقيم).
- يميّز كلمات النفي والأضداد في الإجابات النصية لمنع قبول الجمل المعكوسة (تصنيف `ANTONYM_OR_NEGATION` -> مراجعة المعلم).
- يدعم نسبة التشابه والتسامح الإملائي (`SPELL_TOLERANT`)، معايير الكلمات المفتاحية (`PARTIAL_RUBRIC`)، وهامش السنوات للتواريخ (`HISTORY_DATE`).
- أي إجابة غير مؤكدة آلياً تُصنّف `NEEDS_TEACHER_REVIEW` وتظهر تفاصيل التعليل ونسبة التشابه للمعلم في `HomeworkSubmissionReviewScreen`.

## 7. تسليم الدفتر اليدوي وصلاحيات الوصول للصور (`media.ts`)
- شاشة `HomeworkSubmissionScreen` تعيد استخدام `ImageProcessingUtils` و`HomeworkScanPage` و`PickMultipleVisualMedia` والكاميرا لإلتقاط ومعالجة صفحات متعددة بالترتيب.
- يُحفظ تسليم الدفتر دائماً بحالة `SUBMITTED` (بدون تصحيح آلي). وعندما يختار المعلم `RETURN` مع ذكر السبب، يظهر السبب للطالب ويُسمح له بإعادة رفع نسخة مصححة.
- تخضع مسارات `homework_submission_media` لسياسة صلاحية صارمة (`403 Forbidden` لزملاء الشعبة أو الأساتذة غير المكلفين بالمادة؛ `200 OK` فقط لصاحب التسليم أو أستاذ المادة المكلف أو `ADMIN`).

## 8. المراجعة اليدوية، الاعتماد، والحراسة الرتيبة للدرجة
- يدعم الخادم إجراءات `APPROVE` و`OVERRIDE_GRADE` و`RETURN` مع تسجيل كل تعديل في `homework_reviews` و`homework_answer_reviews`.
- تلتزم الواجهة والقاعدة المحلية (`HomeworkV2Dao.reconcileStudentHomeworksV2`) بحارس رتيب يمنع تراجع الحالة المعتمدة `GRADED` إلى حالة أدنى عند وصول لقطة قديمة.

## 9. التحليلات، التقارير، والمؤشرات الصفرية (`homeworkAnalytics.ts`)
- **قاعدة جوهرية:** الواجب غير المقيّم أو غير المسلّم لا يُحسب كـ `0` أبداً؛ بل يُعاد `null` وتعرض الواجهة `N/A` أو `غير مكتمل التقييم` (`INCOMPLETE_EVALUATION`).
- يشمل تقرير المعلم (`HomeworkReportsScreen`): نسب التسليم ومقامها الدقيق، التسليم في الموعد والمتأخر والفائت، تحليل صعوبة كل سؤال، قوائم التفوق والدعم والتحسن والتراجع، ومعدل إتمام قراءة الدروس منفصلاً تماماً عن الدرجات.

## 10. الرسوم البيانية التفاعلية وجدول الطلبة المثبت العمود
- `GradeDistributionChartCard` و`SubjectBreakdownChartCard` مبنيان بـ `androidx.compose.foundation.Canvas` مع معالجة نقر الأعمدة (`detectTapGestures`) لتصفية جدول الطلبة حسب الفئة.
- `HomeworkStudentsTableSection` يوفر عمود اسم الطالب مثبتاً أثناء التمرير الأفقي، مع الفرز والبحث وتعدد الصفحات.

## 11. الإشعارات الموجهة وحالة الدفع بالخلفية
- ينتج الخادم إشعارات مستهدفة في `user_notifications` (`HOMEWORK_PUBLISHED`, `HOMEWORK_REMINDER`, `HOMEWORK_RETURNED`, `HOMEWORK_GRADED`) مع `relatedId` و`groupId`.
- الضغط على إشعار الواجب في `NotificationsScreen` يوجّه مباشرة إلى `openHomeworkFromNotification(relatedId, groupId)` ويفتح تفاصيل الواجب.
- **بيان شفاف لحدود الدفع الخارجي:** تم توفير نقطة `/api/v1/devices/push-token` لتسجيل رمز الجهاز، ولكن بدون اعتماد بيانات خادم FCM (`remotePushProvisioned = false`) يعتمد تسليم الإشعارات على المزامنة داخل التطبيق والتنبيهات المحلية المجدولة على الجهاز.

## 12. تتبع قراءة الدروس (`student_content_progress`)
- تسجل شاشات الدروس (`SubjectTimelineScreen`, `ClassKnowledgeBaseScreen`) فتح الدرس وإتمامه محلياً وعبر `POST /api/v2/student/contents/:id/progress` لعرض مؤشر مستقل في تحليلات المعلم.

## 13. ترقية قاعدة البيانات المحلية Room (`30 -> 31`)
- أضيفت الجداول الآمنة للطلاب فقط (`cached_homeworks_v2`, `homework_attempt_drafts`, `homework_composer_drafts`, `student_content_progress`) مع ترقية غير تدميرية `MIGRATION_30_31` تحافظ على كافة البيانات السابقة (دون `fallbackToDestructiveMigration`).

## 14. أوامر التحقق
- اختبارات الخادم والتدقيق البرمجي:
  `npm --prefix server run lint && npm --prefix server test`
- اختبارات Android والبناء:
  `gradle :app:testDebugUnitTest :app:assembleDebug --no-daemon --no-configuration-cache --max-workers=2`

## 15. Release audit status — 2026-12-08

### Implemented and verified in source
- Role-separated Compose student/teacher homework screens and the question composer/attempt/submission/review/report components.
- V2 D1 entities for questions, answer keys, attempts, submissions, reviews and individual lesson progress; migration 0052 was verified against a local SQLite restore of the canonical D1 SQL export. This was a local validation only; production migration has not yet been applied.
- Server-side teacher/group/subject assignment checks for normal teacher actions; student-only guards for student homework routes and lesson-progress reads/writes.
- Arabic text normalization/fuzzy grading, per-attempt deterministic question/option shuffle and answer-key exclusion from student payloads, covered by focused tests.
- Idempotent repeated publish behavior; repeated publish of an already-published V2 homework returns the existing version rather than emitting another publish event.
- Android Room migration 30→31 and composite student/content progress key.
- Test results at audit time: Android 481/481 unit tests; server 71 files / 532 tests; TypeScript `npm run types` passed.

### Known work still required before claiming full completion
1. Published-version snapshots currently preserve question data and selected version settings, but not a complete immutable snapshot of every displayed homework field and attachment manifest. Student details still read mutable fields from `homeworks`; post-publication edits can therefore change title/due date/media presentation for older attempts. Add full snapshot metadata/media and resolve each attempt from its own version.
2. Editing an already-published homework with student activity creates and activates a new version immediately. Add an explicit draft-new-version → preview → publish/activate flow, retain the prior active version until activation, and notify affected students once.
3. Lesson-progress endpoints now enforce live STUDENT role and server-derived total page count, but the current contract still accepts client-reported viewed-page count/progress-related completion signals. Add server-verifiable per-page view receipts and calculate progress/completion exclusively from those receipts; keep this metric separate from proven learning mastery until validated.
4. `teacher_assignments` is read as the authorization source, but this repository still needs a complete administrative workflow to create, review, change and revoke teacher-to-class-and-subject assignments, with an audit trail and ambiguity handling.
5. In-app notification records are created and deduplicated. Push-token registration exists, but no configured FCM sender/credential-backed delivery path has been verified; system notifications while the app is closed remain pending.
6. No full interactive acceptance matrix has yet been run on a physical S9 after installing the new signed release. Unit tests do not replace role-by-role end-to-end tests for creating, solving, submitting notebook images, grading, reports, image access and notification navigation.
7. Calibrate fuzzy Arabic/English grading against a teacher-approved corpus, especially negation, short words, dialects, transliteration, semantically close wrong answers and partial-credit rubrics. Ensure uncertain cases remain in manual review.
8. Verify reports against real synthetic cohorts and approved grade bands; validate empty cohorts, late submissions, withdrawn/inactive memberships, ungraded notebook work, pagination and all denominator definitions.
9. Verify offline draft/answer/submission retries and conflicts against a real network interruption; confirm server acknowledgement is required before showing a submission as received.

### Deployment state at audit time
- Canonical production D1 is `tanweer-staging-db` (ID `603edee6-c5f7-4158-8256-24b109110ec0`). The separate rollback database `tanweer-db` was not modified.
- A full SQL export of the canonical D1 was saved locally before deployment and its SHA-256 was recorded in the release backup manifest.
- Migration 0052 has been restored/applied only to an isolated local SQLite copy for schema validation; it has not been applied to remote production D1.
- The Worker has not yet been deployed from this change set.
- Version was raised to 1.2.1 / versionCode 121. A signed Release must be built through the main-only GitHub workflow so its signature matches the existing S9 installation; the local Debug APK must not be installed over the signed Release.
