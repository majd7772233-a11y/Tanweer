# GPT.md — Tanweer Engineering Context

> هذا الملف سياق تشغيل للمساعدين والمساهمين التقنيين، وليس بديلاً عن الكود. قبل أي عمل جوهري، تحقق من HEAD والفرع والملفات والاختبارات الفعلية. عند التعارض، تتقدم حالة الكود الحالية على أي سجل تاريخي.

## 1. هوية المشروع

- الاسم: Tanweer / تنوير.
- الغرض: منصة مدرسية تعاونية للدروس والواجبات والاختبارات والفعاليات والتقويم والجداول والأسئلة والكتب والمحادثات والإشعارات والحوكمة والمساهمات الطلابية.
- المبدأ: الطلاب مساهمون وليسوا متلقين فقط. حافظ على ملكية المحتوى ومسارات المساهمة المقيّدة بالصلاحيات.
- اللغة: العربية أولاً والإنجليزية ثانياً، مع دعم RTL/LTR وتزامن موارد اللغتين.
- التوجه البصري: Liquid Glass متقن بعمق وشفافية وإضاءة وحركة حقيقية، مع تجنب واجهات CRUD العامة.
- Application ID الوحيد: com.magd.tanweer.
- الاسم العربي: تنوير. الاسم الإنجليزي: Tanweer.

## 2. مصدر الحقيقة وGit

- مستودع GitHub: majd7772233-a11y/Tanweer.
- الفرع الافتراضي وطويل الأجل: main.
- تم دمج PR #6 الخاص بتوحيد التطبيق والخادم في 6 ديسمبر 2026.
- Merge Commit: 325c7aafaee33987d76b85ff2164c9e4d0d486e1.
- تم الحفاظ على التاريخ باستخدام Merge Commit؛ لم يُستخدم force push.
- تم حذف فروع العمل السابقة بعد الدمج؛ الفرع المعتمد والوحيد للتطوير والدمج هو `main`.
- نفّذ التطوير مباشرة على `main` المحدّث دون إنشاء فروع تطوير إضافية إلا بقرار صريح جديد.
- لا تعِد كتابة التاريخ المشترك، ولا تتجاوز المراجعة وCI.
- GitHub أعاد `protected=false` لفرع `main` في نقطة التحقق بتاريخ 6 ديسمبر 2026. حراس الفروع داخل Workflows لا تعادل GitHub Rulesets أو Required Status Checks. لا تدّعِ أن الدفع المباشر محظور.
- نتائج CI وWrangler dry-run ونشر Worker واختبارات الجهاز أربع حالات مختلفة؛ لا تخلط بينها.

## 3. بنية التشغيل المعتمدة

### تطبيق Android

- Kotlin وJetpack Compose.
- تطبيق واحد وApplication ID واحد؛ لا توجد Product Flavors لبيئات Production/Staging ولا source set باسم app/src/staging.
- Debug وRelease نوعا بناء اعتياديان.
- إصدار مخطط Room الحالي: 34. راجع TanweerDatabase.kt وترحيلاته قبل أي تعديل قاعدة محلية.
- المسارات الأساسية:
  - app/src/main/java/com/magd/tanweer/data/ لتخزين Room والنماذج والاتصال البعيد وتشخيص الشبكة (`data/network/`) والمستودعات والمحاكاة والمزامنة.
  - app/src/main/java/com/magd/tanweer/data/model/CatalogV2Models.kt و`app/src/main/assets/books/catalog.v2.json` لمكتبة الكتب المدرسية (362 كتاباً و203 عائلة كتاب ضمن المنهج اليمني الموحّد `yemen-national-curriculum`؛ «نسخة الغلاف 2017» و«نسخة الغلاف 2014» طبعتا غلاف للمنهج نفسه وليستا منهجين منفصلين؛ `books-v1` مخفي ولا يظهر كطبعة؛ دعم `part_number` و`volume_kind` مثل `combined_full_copy` و`unsegmented_complete`؛ تحقق صارم من `sha256` و`size_bytes > 0`؛ فصل تثبيت المستخدم عن حالة الملف العام؛ مزامنة مشروطة بـ`ETag`/`Last-Modified`/`contentHash` وجدولة `BookCatalogSyncWorker` عند الإقلاع).
  - استعادة البيانات القديمة وأرشيفها وإدارة ملفات PDF: تبقى سجلات وإحصائيات `SharedPreferences` القديمة غير المنسوبة مرئية وقابلة للاسترداد أو الأرشفة (بما فيها السجلات ذات الإحصائيات فقط `isPrefsOnly`)؛ لا تُحتسب السجلات المؤرشفة لحساب المستخدم ضمن `totalUnassignedCount` (`archivedPrefsKeysCount` منفصل عن `unassignedPrefsKeysCount` و`confirmedPrefsKeysCount`) ولا يظهر لها زر استرداد جماعي؛ تتحقق `ReadingPageActivityPolicy.migrateLegacyPrefsForUser` صراحةً من نجاح `writeEditor.commit()` قبل حذف أي مفتاح قديم ومن نجاح `delEditor.commit()` قبل احتساب المفتاح مرحَّلاً (`writeCommitted`/`deleteCommitted`/`failedCount`) وتعيد `resolveLegacyBookToEdition`/`keepLegacyBookInArchive` قيمة `Boolean` تمنع تغيير Room أو إزالة الأرشفة عند الفشل. في `PdfBookManager`، أُزيل الحذف التلقائي لملفات `.pdf.part` و`.pdf.part.meta` بعد 30 يوماً؛ تُحفظ التنزيلات القابلة للاستكمال افتراضياً، ويتطلب تنظيف النسخ التالفة (`.corrupt-*`) أو التنزيلات المتوقفة القديمة (> 30 يوماً) تأكيداً صريحاً منفصلاً من المستخدم مع حماية التنزيلات النشطة وقفل التزامن `cleanupLock`.
  - السبورة التفاعلية TanBoard (`externalSyncsLocalSnapshot: false`): لقطات Room المحلية مستقلة عن غرف Spahboard الخارجية، مع ضغط محلي غير فاقد للبيانات (`TanBoardSnapshotCodec`, GZIP+Base64) للقطات الأكبر من 512 KiB (حتى حد خام 4 MiB / مخزّن 1 MiB) وتصنيفها كـ`LOCAL_SAVED` (`LOCAL_ONLY_OVERSIZED`) دون فقدان البيانات أو فشل صامت. يتحقق `TanBoardSnapshotCodec.validateSnapshotJson` و`validateSnapshotObject` في JS بقواعد موحّدة (بما يشمل أعداد الفهارس المرمّزة كـ`0.0`/`1.0` ضمن `Int.MAX_VALUE` و`updatedAt` ضمن `MAX_SAFE_INTEGER` ومفاتيح غلاف التخزين المسموحة `tanboard_pages`/`sapah_board_pages`/`boardState` وصحة JSON الداخلي داخل `raw` قبل أي تفريغ). يفك `tanboard-bridge-adapter.js` غلاف التخزين قبل تمريره إلى المحرك، ويتحقق فعلياً من الفراغ في `resetBoardState` (مع كشف الأنواع الفاسدة وحاويات التراجع/التحديد والمؤقتات) ومن اكتمال الاستعادة في `verifyRestoredState` (رفض `false` المتزامن أو عبر `Promise` أو التحميل الجزئي)، ويتراجع للوحة السابقة (`rollbackBoardState`) عند الفشل مع إبقاء الحفظ مقفلاً (`saveBlocked` + `TanBoardLoadGuard`) وعدم تبديل `boardId` قبل التحقق. راجع [عقد TanBoard](docs/TANBOARD_SNAPSHOT_RESTORE_CONTRACT.md).
  - app/src/main/java/com/magd/tanweer/ui/ للواجهات والتنقل والمكونات والشاشات (بما فيها `AuthUiState` ومركز «مساعدة الاتصال» `SubScreen.CONNECTION_HELP`).
  - app/src/main/java/com/magd/tanweer/util/ للمساعدات والمنطق المشترك.
  - app/src/test/ لاختبارات JVM وRobolectric والسياسات والواجهات.
  - app/src/androidTest/ لاختبارات instrumentation.
- كل بناء Android يستخدم عنوان API نفسه: https://tanweer.magd.workers.dev/.
- خدمة المحاكاة المستقلة تستخدم https://tanweer-simulations.magd.workers.dev/.
- لا تُعد إدخال flavors أو Application ID تجريبي دون قرار معماري جديد وصريح.

### الأدوات والإصدارات

- Android compile SDK 36، وmin SDK 23، وtarget SDK 36.
- Java/Kotlin bytecode target 11.
- CI يستخدم JDK 21.
- Gradle Wrapper 9.3.1.
- Android Gradle Plugin 9.0.0.
- Kotlin 2.3.21.
- راجع gradle/libs.versions.toml قبل إضافة أو ترقية أي dependency.
- شرط Node للخادم >=22.12.0؛ CI يستخدم Node 24.
- إدارة الحزم للخادم npm مع server/package-lock.json الملتزم به.

### خادم Cloudflare

- اسم Worker الرئيسي: tanweer.
- عنوان API: https://tanweer.magd.workers.dev.
- Runtime: Cloudflare Worker بـTypeScript.
- قاعدة D1 المعتمدة: tanweer-staging-db، UUID: 603edee6-c5f7-4158-8256-24b109110ec0.
- كلمة staging في اسم مورد D1 اسم داخلي قديم فقط؛ هذه قاعدة البيانات النشطة المعتمدة وليست بيئة Staging.
- ترحيلات D1 في server/src/db/migrations/. توجد 55 ملف SQL محلياً حتى `0057_tanboard_nullable_external_mode.sql` (مع أرقام تاريخية محجوزة قبل 0023؛ الهجرة `0057` محلية فقط ولم تُطبَّق على D1 البعيد). أعد قراءة حالة D1 الفعلية قبل تطبيق أي migration على قاعدة بعيدة.
- ربط Durable Object النشط: CHAT إلى GroupChatDO في Worker الرئيسي. راجع server/wrangler.jsonc والربط المنشور قبل أي تغيير.
- Worker السابق tanweer-staging متقاعد؛ endpoint العام يعيد HTTP 410 ولا توجد له bindings نشطة إلى D1/DO. Namespace التجريبي لـDurable Objects تم إنهاؤه بعد حفظ نسخة صالحة.
- قاعدة Production السابقة tanweer-db، UUID: c937c1d8-77dd-4292-a27c-43cf4bd78eae، محفوظة دون ربط كخيار رجوع مؤقت. لا تطبق عليها migrations ولا تحذفها أثناء التطوير الاعتيادي.
- Worker tanweer-simulations خدمة أصول ثابتة مستقلة. لا تدمجه مع API Worker أو D1.

## 4. الثقة والبيانات والصلاحيات

- الخادم هو المرجع للبيانات المشتركة والمصادقة والعضوية والصلاحيات والتغييرات المقبولة.
- Room هو طبقة التخزين المؤقت والعمل دون اتصال؛ التغييرات المحلية المعلقة تستخدم سياسات queue/reconciliation الموجودة.
- لا تخلط بين لقطة cache وبين لقطة جرى التحقق من حداثتها من الخادم.
- اشتق هوية الفاعل من الجلسة الموثقة. لا تثق بدور أو هوية مالك أو عضوية مجموعة يرسلها العميل.
- أعد التحقق من العضوية الفعالة ونطاق المورد في كل عملية خادم تتطلب ذلك.
- ظهور عنصر في الواجهة ليس حاجزاً أمنياً؛ يجب أن يفرض الخادم الصلاحيات مستقلاً.
- محتوى المحادثات الخاصة ومرفقاتها للمشاركين فقط. محتوى المجموعات ومرفقاتها يتطلب وصولاً صحيحاً وعضوية فعالة.
- لا تسجل كلمات المرور أو الرموز أو نصوص المحادثات الخاصة أو بايتات المرفقات أو الأسرار.
- لا تصف الاتصال الآمن أو فحص الصلاحيات بأنه تشفير طرف إلى طرف E2EE. لا يوجد بروتوكول E2EE موثق هنا.
- لا تضف owner secret افتراضياً ولا تضع أسرار المالك في Android.
- لا تضع credentials حية أو مفاتيح توقيع أو بيانات اتصال شخصية أو بيانات مستخدمين في ملفات Git.

## 5. الأدوار والثوابت الوظيفية

التسلسل: STUDENT ثم MODERATOR ثم TEACHER ثم ADMIN ثم SYSTEM_OWNER.

- الطلاب يستطيعون المساهمة في مسارات المحتوى الأكاديمي المعتمدة.
- حافظ على ملكية المؤلف؛ تعديل محتوى الآخرين أو حذفه يتطلب صلاحية أو مسار حوكمة مناسباً.
- SYSTEM_OWNER دور عام وليس دور مجموعة.
- ترقية TEACHER تمر بمسار التحقق والموافقة؛ لا تنشئ ترقية ذاتية تسمح بتجاوز الصلاحيات.
- لا تعدّل الجدول الرسمي المستقر بصمت؛ استخدم مسار الاقتراح أو التفويض المعتمد.
- اختبر ظهور الميزة في UI، وتفويض API، ونطاق المورد كلّاً على حدة.

## 6. الوسائط والتخزين

- الصور العامة للدروس والواجبات تحفظ في D1 داخل media_blobs كـBLOB؛ حد رفع الصورة العامة الحالي 1,800,000 بايت.
- يتحقق مسار رفع الصور من تواقيع الملفات JPEG/PNG/WebP/GIF، ويحسب SHA-256 ويسجل ملكية الرافع. لا تثق باسم الملف أو MIME الذي يرسله العميل كدليل على النوع.
- GET /api/v1/media/:id يتطلب Bearer token صالحاً ويتحقق من رابط الملف بالمحتوى وعضوية المجموعة الفعالة، عدا السياقات المصرح بها مثل الأدوار الإدارية. الاستجابة تستخدم Cache-Control: private, no-store.
- مرفقات المحادثات الخاصة والجماعية تستخدم مسارات metadata وauthorization خاصة؛ الأنواع المسموحة تختلف حسب الميزة. راجع privateChat.ts وgroupChatAttachments.ts قبل تعديل MIME.
- مسار مرفقات المحادثة الجماعية يقبل حالياً JPEG/PNG/WebP/GIF/PDF وaudio/mp4 ضمن حد 1,800,000 بايت؛ مدة الملاحظات الصوتية محدودة ويتم فحصها في الخادم.
- لا تصف تخزين D1 بأنه مشفر at-rest ما لم تثبت إعدادات الخدمة ذلك. ولا تقل إن R2 يستخدمه تنفيذ الوسائط الحالي.
- المحاكاة تنزل على حدة، مع تحقق catalog/path وSHA-256 وحجم البايتات قبل نقل الملفات إلى التخزين الخاص بالتطبيق.

## 7. أوامر التطوير والتحقق

### Android على Windows PowerShell

    .\gradlew.bat testDebugUnitTest
    .\gradlew.bat assembleDebug

Release الموقّع عملية منفصلة تتطلب إعداد التوقيع المصرح به. مسار Release في GitHub لا يعمل إلا بعد workflow_dispatch يدوي من main مع build_release=true. لا تعرض محتويات keystore أو كلمات المرور في السجلات.

### Server

    cd server
    npm ci
    npm run types
    npm test -- --run
    npx wrangler deploy --dry-run --env=''

- npm run dev يشغّل Worker محلياً.
- npm run db:migrate:local يستهدف D1 المحلية ضمن إعداد Wrangler.
- npm run db:migrate:prod أمر remote migration؛ لا تستخدمه باستخفاف أو كاختبار.
- افحص package scripts وWrangler config وقائمة migrations والقاعدة المقصودة قبل تشغيل أي أمر بيانات.

### انضباط التحقق

1. اقرأ حالة Git الحالية والملفات الدقيقة المرتبطة بالمهمة.
2. اقرأ هذا الملف وPROJECT_ARCHITECTURE.md والوثائق النشطة ذات الصلة؛ راجع docs/archive للسياق التاريخي فقط.
3. أعد إنتاج الخلل وحدد السبب الجذري قبل التعديل.
4. أضف اختبارات انحدار للسلوك المتغير؛ لا تضعف الاختبارات للحصول على نجاح شكلي.
5. نفذ الاختبارات المستهدفة ثم أوامر CI الكاملة ذات الصلة.
6. راجع git diff --check والفرق كاملاً وHEAD النهائي وحالة working tree.
7. أبلغ PASS / FAIL / NOT RUN بدقة. نجاح CI لا يساوي قبولاً على جهاز فعلي.
8. حافظ على اتساق الوثائق مع الكود وإعداد النشر الفعلي.

## 8. CI/CD وسلامة النشر

مسارات العمل النشطة:

- .github/workflows/build-android.yml: فحص واختبارات جسر TanBoard عبر Node 24 (`app/src/test/js/tanboard-bridge-adapter.test.cjs`) ثم Android Unit Tests وDebug APK والتحقق ورفع artifact عند PRs ودفعات main. Release الموقّع يتطلب workflow_dispatch يدوياً؛ والحارس يقصره على main.
- .github/workflows/test-server.yml: npm dependency audit وTypeScript والاختبارات وWrangler dry-run لإعداد Worker الرئيسي. لا ينشر ولا يطبق migrations.
- .github/workflows/deploy-server.yml: workflow_dispatch يدوي فقط؛ أول خطوة تتحقق من الحدث وrefs/heads/main قبل checkout أو Cloudflare credentials أو migrations أو deploy. يتحقق من الكود ثم يطبق migrations على D1 المرجعية وينشر Worker. هذا إجراء عالي التأثير ويتطلب موافقة صريحة.
- .github/workflows/generate-books-catalog.yml: يولد كتالوج الكتب من GitHub Releases ويلتزم catalog.json إلى main؛ راجع صلاحياته وسلوكه قبل تشغيله.
- لا يوجد Workflow نشر Staging نشط.
- لا تشغّل نشر Production أو D1 migration أو تغيير Cloudflare secrets/bindings أو نشر المتجر أو تنظيف موارد Cloudflare ضمن عمل توثيق أو كود اعتيادي.

## 9. الوثائق النشطة

- README.md: تعريف المشروع والبدء السريع وأوامر البناء والحدود التشغيلية.
- GPT.md: هذا السياق الهندسي الداخلي.
- PROJECT_ARCHITECTURE.md: وصف معماري حالي مفصل.
- ROADMAP.md: يحتوي حالياً على الغرض والتعليمات فقط. قائمة المراحل التفصيلية محذوفة مؤقتاً إلى أن تُعد خارطة طريق محدثة.
- docs/README.md: فهرس الوثائق الحية والمؤرشفة.
- docs/SIMULATIONS_INTEGRATION.md: خدمة المحاكاة المستقلة وتكامل Android.
- docs/TANBOARD_SNAPSHOT_RESTORE_CONTRACT.md: عقد التحقق واستعادة وتفريغ لقطات TanBoard وقفل الحفظ والتراجع.
- server/README.md: تشغيل الخادم وتخزين الوسائط وضوابط النشر.
- server/vendor/picomatch/UPSTREAM_SECURITY_PATCH.md: سجل التصحيح الأمني المحدد.
- Change Log/1.2.2.md: سجل تغييرات الإصدار الحالي (السبورة التفاعلية TanBoard).
- Change Log/1.2.0.md: سجل تاريخي لتغييرات الإصدار.

التقارير والتسليمات وخطط المراحل التاريخية موجودة في docs/archive/. قد تحتوي على بيانات فرع أو بيئة أو اختبار قديمة؛ لا تستخدمها لتحديد الحالة الحالية دون تحقق.

## 10. تفضيلات التنفيذ ومعايير الإكمال

- فضّل Kotlin/Java لتطبيق Android وTypeScript لخادم Worker.
- حافظ على تكافؤ العربية والإنجليزية، وتجنب النصوص المضمنة hardcoded في واجهة الإنتاج.
- لا تضف Fragments أو تغييرات معمارية غير لازمة؛ افحص الأنماط الحالية أولاً.
- افحص version catalog وإمكانية الاعتماد قبل إضافة dependency.
- أضف الاختبارات وحدّث الوثيقة المرتبطة بنفس مجموعة التغيير.
- أبقِ الملفات المولدة والنسخ الاحتياطية والأسرار وAPKs وتقارير العمليات خارج Git ما لم يتطلب المشروع صراحةً إدراج artifact.
- لا تعتبر العمل مكتملاً قبل التحقق من التنفيذ والاختبارات والوثائق وحالة Git النهائية.

## 11. سياسة التوثيق وخارطة الطريق

ملف ROADMAP.md لا يحتوي حالياً على قائمة مراحل نشطة. تم إخفاء المراحل القديمة مؤقتاً بقرار إعادة تنظيم التوثيق بتاريخ 6 ديسمبر 2026 وحُفظت نسختها السابقة خارج المستودع. لا تنشئ خارطة مراحل جديدة قبل مراجعة المعمارية الحالية والأعمال المنجزة وبوابات القبول المفتوحة. صنّف المقترحات بوضوح ولا تعرضها كميزات منشورة.
