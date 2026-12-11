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

## 13. ترقية قاعدة البيانات المحلية Room (`30 -> 31 -> 32`)
- **`MIGRATION_30_31`:** أضيفت الجداول الآمنة للطلاب فقط (`cached_homeworks_v2`, `homework_attempt_drafts`, `homework_composer_drafts`, `student_content_progress`) مع ترقية غير تدميرية تحافظ على كافة البيانات السابقة (دون `fallbackToDestructiveMigration`).
- **`MIGRATION_31_32`:**
  - تحويل المفتاح الأساسي في `cached_homeworks_v2` إلى مفتاح مركب `(id, studentId)` لعزل البيانات بين الحسابات على نفس الجهاز، وإضافة `versionNumber`, `availableFrom`, `offlinePendingSync`.
  - إضافة `versionNumber`, `attemptNumber`, `queuedAt` في `homework_attempt_drafts`.
  - إضافة جدول الطابور المحلي الدائم `handwritten_submission_queue` (`HandwrittenSubmissionQueueEntity`) لحفظ صور الدفتر المعالجة محلياً قبل محاولة الرفع وإعادة المزامنة تلقائياً عند عودة الشبكة (`flushPendingHomeworkSubmissions`).
  - توسيع `student_content_progress` بحقول التوثيق الفعلي للصفحات (`progressStage`, `completionPolicy`, `lastVerifiedPageId`, `verifiedPageIdsJson`).

## 14. التحصين المكتمل في التحديث v2 Hardening (D1 0053 + Android)
1. **إصدارات غير قابلة للتعديل ومسودة آمنة (`homework_versions`):**
   - فصل مسودة التعديل (`POST /api/v1/homeworks/v2/:id/draft-version`) عن الإصدار المنشور النشط.
   - معاينة الطالب الآمنة قبل النشر (`GET /api/v1/homeworks/v2/:id/draft-version/preview`) وتأكيد النشر الصريح مع سبب التعديل (`POST .../draft-version/publish`) وسجل الإصدارات (`GET .../versions`).
   - ربط كل محاولة طالب وكل تسليم دفتر برقم الإصدار الفعلي (`versionId`, `versionNumber`).
2. **المراجعة الذكية وتحديد صفحات إعادة التصوير:**
   - عرض تفاصيل التدقيق الذكي (`matchedAlternateText`, `matchedKeywords`, `achievedPoints`, `missingPoints`, `hasSemanticConflict`) وإمكانية قبول/رفض/قفل الإجابة (`isTeacherLocked`).
   - استخدام الإجراء الموحد `"RETURN_FOR_REVISION"` مع اختيار أرقام الصفحات المطلوب إعادة تصويرها (`pagesToRetake`) وعارض صور يدعم التكبير باللمس (`Pinch-to-Zoom`).
3. **إدارة إسنادات المعلمين وتقرير الفجوات (`AdminDashboardScreen`):**
   - واجهة متكاملة لإنشاء وحذف إسنادات المعلمين للمواد والشعب مع عرض فجوات التغطية (`unassignedTeachers`, `uncoveredSubjectsInActiveSchedules`, `assignmentsMissingMembership`, `recentAuditLogs`).
4. **سياسات التقييم المخصصة وتوثيق تقدم الدروس:**
   - شاشة تعديل حدود التقدير (`GET/POST/PUT /api/v1/grading-policies`) مع التحقق التنازلي الصارم بين `0` و`100`.
   - توثيق مشاهدة صفحات الدروس فعلياً عبر `POST /api/v1/contents/:id/pages/:pageId/view` ومعالجة الدروس بلا مرفقات تحت سياسة `READING_ONLY_NO_PAGES` مع إظهار إخلاء المسؤولية بوضوح.
5. **قنوات الإشعارات (`TanweerNotificationManager`):**
   - تسجيل القنوات `homework_updates`, `homework_reminders`, `homework_reviews` المتطابقة مع مسار FCM HTTP v1 على الخادم.

## 15. أوامر التحقق
- اختبارات الخادم وفحص الأنواع:
  `npm --prefix server run types && npm --prefix server test`
- اختبارات Android والبناء:
  `./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --no-configuration-cache`

## 16. Release verification status — 2026-12-10

### Verified in build container
- **Server (`server/`):** `npm --prefix server run types` (0 errors) and `npm --prefix server test` (**72/72** files, **537/537** tests passed), covering D1 migration `0053_homework_v2_hardening.sql`, RBAC, version immutability, staged draft preview/publish, smart grading, lesson page verification, teacher assignments audit, grading policies, and analytics.
- **Android client:** `:app:assembleDebug` and `:app:testDebugUnitTest` passed (**105** suites, **492/492** unit & Robolectric tests, **0** failures/errors/skipped), including `DatabaseMigrationTest` (`MIGRATION_31_32` & multi-account cache isolation), `HomeworkV2PipelineTest` (round-trip of all 9 question types, attempt wire mapper, zero-page lesson policy, and notification channels `homework_updates`/`homework_reminders`/`homework_reviews`), and `HomeworkV2UiTest`.

### External / physical-device steps still outside build container
1. Apply D1 migration `0053_homework_v2_hardening.sql` to remote Cloudflare D1 `tanweer-staging-db` (`603edee6-c5f7-4158-8256-24b109110ec0`) and deploy the updated Worker.
2. Configure live FCM service account credentials in Worker secrets for background push delivery when the app is closed.
3. Build the signed Release APK/AAB via the release workflow and verify full end-to-end flows (network interruption retry, camera/gallery handwritten pages upload, push wake-up, and reports on synthetic/live cohorts) on a physical Samsung S9 device.

