# Tanweer — Project Architecture

تاريخ المراجعة: 6 ديسمبر 2026
مصدر الكود: Git branch main
آخر دمج لتوحيد المنصة: 325c7aafaee33987d76b85ff2164c9e4d0d486e1

هذا المستند يصف البنية الحالية حسب الملفات وإعدادات Git بعد توحيد التطبيق والخادم. عند أي اختلاف، راجع الكود وبيانات Cloudflare الحية قبل التنفيذ.

## 1. تعريف النظام

تنوير منصة مدرسية تعاونية تدعم:

- الدروس والمحتوى والوسائط.
- الواجبات والمهام والاختبارات والفعاليات.
- الفصول والمجموعات والعضويات والصلاحيات.
- التقويم والجداول والمقترحات والتصويت والحوكمة.
- الأسئلة والأجوبة ومكتبة الكتب وPDF.
- المحادثات الجماعية والخاصة ومرفقاتها.
- الإشعارات والمزامنة والعمل دون اتصال.
- المساهمات الطلابية وطلبات الأدوار.

المبدأ المركزي: بيانات المدرسة المشتركة يحكمها الخادم، بينما يوفر Android التخزين المحلي وواجهة الاستخدام واستمرار العمل دون اتصال.

## 2. هوية التطبيق والخدمات

| الجانب               | القيمة                                        |
| -------------------- | --------------------------------------------- |
| Arabic display name  | تنوير                                         |
| English display name | Tanweer                                       |
| Android namespace    | com.magd.tanweer                              |
| Application ID       | com.magd.tanweer                              |
| API Worker           | tanweer                                       |
| API origin           | https://tanweer.magd.workers.dev/             |
| Simulations Worker   | tanweer-simulations                           |
| Simulations origin   | https://tanweer-simulations.magd.workers.dev/ |

يوجد تطبيق Android واحد فقط. Debug وRelease نوعا بناء، وليسا بيئتين منفصلتين. لا توجد Product Flavors أو Staging Application ID أو app/src/staging.

خدمة المحاكاة أصل ثابت مستقل؛ لا تستخدم قاعدة D1 الخاصة بالـAPI ولا تعد جزءاً من Worker الخادم.

## 3. فروع Git وإدارة المصدر

- مستودع GitHub: majd7772233-a11y/Tanweer.
- الفرع الافتراضي وطويل الأجل: main.
- PR #6 الخاص بالتوحيد أُغلق بصفته Merged في 6 ديسمبر 2026.
- Merge commit: 325c7aafaee33987d76b85ff2164c9e4d0d486e1.
- الدمج احتفظ بتاريخ commits باستخدام Merge Commit؛ لم يحدث force push.
- تم حذف فروع العمل السابقة بعد الدمج؛ الفرع المعتمد والوحيد للتطوير حالياً هو `main`.
- في نقطة التحقق وقت إعداد الوثائق كان `main` و`origin/main` متطابقين محلياً على Merge Commit وكان working tree نظيفاً.
- GitHub metadata أعاد `protected=false` لفرع `main`. حراس Workflows لا تعادل GitHub Branch Protection أو Rulesets أو Required Status Checks.
- لا تفترض أن push المباشر محظور، ولا تنشئ فروع تطوير إضافية أو تغيّر حماية الفروع دون قرار صريح جديد.

## 4. تطبيق Android

### التقنية وإعداد Gradle

- Kotlin وJetpack Compose.
- Android Gradle Plugin 9.0.0.
- Kotlin 2.3.21.
- Gradle Wrapper 9.3.1.
- CI يستخدم JDK 21.
- compileSdk 36، minSdk 23، targetSdk 36.
- Java/Kotlin bytecode target 11.
- Room schema version 34.
- dependency versions محفوظة في gradle/libs.versions.toml.
- التطبيق يحمل التطبيق نفسه في Debug وRelease. لا يوجد source set لبيئة Staging.

### خريطة المصدر

- app/src/main/java/com/magd/tanweer/MainActivity.kt: نقطة دخول Activity.
- app/src/main/java/com/magd/tanweer/ui/: Compose UI والتنقل والشاشات والمكونات.
- app/src/main/java/com/magd/tanweer/data/local/: Room entities وDAOs وقاعدة البيانات.
- app/src/main/java/com/magd/tanweer/data/remote/: API models والاتصال وRealtime.
- app/src/main/java/com/magd/tanweer/data/network/: مراقبة حالة الشبكة وتشخيص الاتصال التتابعي وتصنيف أخطاء النقل ومركز الاسترداد الآمن.
- app/src/main/java/com/magd/tanweer/data/repository/: عمليات المجال وربط البيانات المحلية والبعيدة.
- app/src/main/java/com/magd/tanweer/data/sync/: تنسيق Outbox والمزامنة.
- app/src/main/java/com/magd/tanweer/data/simulations/: كتالوج المحاكاة وتنزيلها والتحقق منها.
- app/src/main/java/com/magd/tanweer/data/pdf/: إدارة الكتب والملفات وPDF (مع تحقق `SHA-256` والحجم قبل قبول الملفات المخبّأة).
- app/src/main/java/com/magd/tanweer/data/tanboard/: السبورة التفاعلية ومخزن اللقطات المحلية المضغوطة غير الفاقدة للبيانات (`TanBoardSnapshotCodec`).
- app/src/main/java/com/magd/tanweer/util/: سياسات ومساعدات مشتركة.
- app/src/test/: اختبارات JVM وRobolectric والسياسات والواجهات.
- app/src/androidTest/: اختبارات Android instrumentation.

هذه خريطة للحدود الرئيسية؛ لا تعتبرها قائمة كاملة بكل الملفات أو الشاشات.

### التخزين والمزامنة

- Room قاعدة محلية وcache لتقديم واجهة المستخدم والعمل دون اتصال.
- الخادم المرجع للبيانات المشتركة والعضويات والصلاحيات والقبول النهائي للتغييرات.
- UnifiedMutationQueue يحتفظ بالتغييرات التي تحتاج إرسالاً أو إعادة محاولة.
- يجب التحقق من generation/version وسلامة لقطة الخادم قبل إرسال تغييرات قديمة أو استبدال snapshot محلي.
- الحالات غير المكتملة أو Offline/Error لا يجوز عرضها كنجاح تحقق من الخادم.
- يجب الحفاظ على Pending/Syncing/Failed وفق السياسات الحالية وعدم فقد عناصر Outbox عند refresh.

### مكتبة الكتب المدرسية (Catalog v2) والسبورة المحلية

- يستخدم التطبيق كتالوج `app/src/main/assets/books/catalog.v2.json` المحدّث (**362 كتاباً**، **203 عائلة كتاب**، الصفوف 0–12) ضمن المنهج الوطني اليمني الموحّد (`yemen-national-curriculum`).
- يجمع `book_family_id` طبعات الكتاب نفسه؛ «نسخة الغلاف 2017» و«نسخة الغلاف 2014» هما نسختا غلاف للمنهج نفسه وليستا منهجين منفصلين، بينما يظل `books-v1` مخفياً ولا يُعرض كطبعة مستقلة.
- يتم التمييز الصريح بين الكتاب المفرد، والكتب ذات الجزأين (`part_number = 1 / 2`)، والنسخة الكاملة المدمجة (`volume_kind = "combined_full_copy"`) أو غير المقسّمة (`unsegmented_complete`) دون اختراع رقم جزء ثالث أو دمج الأجزاء.
- تبقى هوية كل قراءة وتنزيل وتقدّم وملاحظات ورسوم وإحصائيات قراءة (`tanweer_book_reading_stats`) معزولة حسب `userId` و`editionId`، مع فصل تفضيل التثبيت لكل مستخدم (`UserBookFlagEntity.isPinnedOffline`) عن حالة الملف المحلي العام (`DownloadedEditionFileEntity.isPinnedOffline`).
- يفرض `CatalogV2ParserAndValidator` وجود `sha256` (64 محرف hex) و`size_bytes > 0` كشروط إلزامية، ويُنفَّذ التحديث من الشبكة بشكل مشروط (`ETag`/`Last-Modified`/`contentHash`) عند دخول المكتبة/مدير التخزين مع جدولة `BookCatalogSyncWorker.schedulePeriodicRefresh` في إقلاع التطبيق.
- في استعادة الإحصائيات القديمة (`ReadingPageActivityPolicy` و`TanweerRepository`)، تُكتشف سجلات `SharedPreferences` القديمة سواء وُجدت لها صفوف Room أم لا (`isPrefsOnly`)، وتُفصل عدّادات `unassignedPrefsKeysCount` و`confirmedPrefsKeysCount` عن `archivedPrefsKeysCount` بحيث لا تُحتسب السجلات المؤرشفة كغير منسوبة ولا يُعرض لها زر استرداد جماعي. يُحتسب الترحيل فقط بعد نجاح `writeEditor.commit()` ثم `delEditor.commit()` (`writeCommitted`/`deleteCommitted`/`failedCount`)؛ وعند أي فشل حفظ تبقى المفاتيح الأصلية وحالة الأرشفة وسجلات Room سليمة وقابلة لإعادة المحاولة بشكل متكرر متماثل (idempotent union) مع إشعار خطأ واضح للمستخدم.
- في تخزين PDF (`PdfBookManager`)، لا يحذف `cleanupOrphanedDownloadFiles()` أو التنظيف الافتراضي لليتيمات ملفات `.pdf.part` أو `.pdf.part.meta` القابلة للاستكمال حتى لو تجاوز عمرها 30 يوماً؛ تقتصر الإزالة الافتراضية على ملفات `cacheDir/temp_*.pdf` القديمة أو ملفات `.pdf` المكتملة غير المرتبطة بسجل. يتوفر تنظيف إتلافي صريح منفصل لكل من النسخ الاحتياطية التالفة (`.corrupt-*` عبر `includeCorruptBackups = true`) والتنزيلات المتوقفة القديمة (> 30 يوماً عبر `deleteStalePartialDownloadsDetailed` / `includeStalePartials = true`) مع نوافذ تأكيد مستقلة وحماية كاملة للتنزيلات النشطة وتقرير دقيق للملفات المحذوفة والمحفوظة والفاشلة داخل `synchronized(cleanupLock)`.
- في TanBoard، تبقى اللقطات المحلية مستقلة عن غرف Spahboard الخارجية (`externalSyncsLocalSnapshot: false`)؛ اللقطات التي تتجاوز 512 KiB تُضغط محلياً دون فقدان عبر `TanBoardSnapshotCodec` (GZIP+Base64، حتى 4 MiB خام / 1 MiB مخزّن) وتُوسَم `LOCAL_SAVED` (`LOCAL_ONLY_OVERSIZED`) دون حذف أو فشل صامت. يتحقق `TanBoardSnapshotCodec.validateSnapshotJson` من سلامة JSON الخام والمفكوك وبنية الحقول الأساسية (`{}` فقط صالحة لإعادة التعيين، أما الفراغ و`"null"` والـJSON المعطوب أو غير الكائن فتُعد تالفة). ينفّذ `tanboard-bridge-adapter.js` عملية `resetBoardState` فعلية تمسح `stateManager` والمؤقتات والمفاتيح المحلية والكانفاس عند تحميل لوحة فارغة أو قبل استعادة لوحة أخرى، ويبقي `TanBoardLoadGuard` الحفظ مقفلاً حتى وصول إقرار `onBoardLoadAck` مطابق لـ`requestId`/`boardId`، مع حماية أي لقطة تالفة (خاماً أو مضغوطة) من الاستبدال إلا بعد تأكيد المستخدم ذي الخطوتين (`allowOverwriteCorrupt = true`)، مع مطابقة قواعد المخطط والأعداد (`0..Int.MAX_VALUE` للفهارس مع قبول `0.0`/`1.0` و`0..MAX_SAFE_INTEGER` لـ`updatedAt`) ومفاتيح غلاف التخزين المسموحة (`tanboard_pages`/`sapah_board_pages`/`boardState`) وصحة JSON الداخلي داخل `raw` وفك الغلاف قبل المحرك والتحقق الفعلي من الاستعادة والتفريغ وإلغاء المؤقتات المحمية بـ`loadEpoch` والتراجع للحالة السابقة (`rollbackBoardState`) وإبقاء القفل (`saveBlocked`) عند الفشل. راجع `docs/TANBOARD_SNAPSHOT_RESTORE_CONTRACT.md`.

### إعدادات البناء

- API_BASE_URL ثابت في defaultConfig إلى Worker الرئيسي.
- SIMULATIONS_BASE_URL مستقل وثابت لخدمة المحاكاة.
- بيانات About/الدعم الاختيارية تأتي من local.properties أو CI environment حسب build configuration؛ لا تضف بيانات اتصال شخصية إلى Git.
- Release signing يعتمد على إعداد توقيع خارجي ومتغيرات بيئة؛ لا تحفظ keystore أو كلمات المرور في المستودع.

## 5. خادم Cloudflare

### Runtime

- TypeScript Cloudflare Worker.
- D1 لتخزين البيانات المنظمة والوسائط المرتبطة بها.
- Durable Objects للاتصال الجماعي اللحظي وإدارة جلسات WebSocket والحالة التشغيلية.
- لا تستخدم R2 في مسار تخزين الوسائط الحالي الموصوف في الكود؛ راجع التنفيذ قبل أي تغيير تخزين.

### قاعدة البيانات

- D1 النشطة الوحيدة المرتبطة بالـWorker الرئيسي: tanweer-staging-db.
- Database UUID: 603edee6-c5f7-4158-8256-24b109110ec0.
- كلمة staging في اسم المورد أثر تسمية قديم. القاعدة هي المصدر النشط المعتمد وليست قاعدة لبيئة Worker تجريبية.
- مجلد migrations: server/src/db/migrations/.
- يوجد 55 ملف SQL محلياً حتى `0057_tanboard_nullable_external_mode.sql` (آخر هجرتين `0056_tanboard_boards_and_sharing.sql` و`0057_tanboard_nullable_external_mode.sql` محليتان فقط ولم تُطبَّقا على D1 البعيد).
- عدد ملفات migration لا يثبت بمفرده حالة قاعدة Cloudflare الحية. اقرأ migration list قبل كل remote apply.
- قاعدة tanweer-db القديمة UUID c937c1d8-77dd-4292-a27c-43cf4bd78eae محفوظة كخيار رجوع مؤقت وغير مربوطة بالـWorker. لا تطبق عليها migrations ولا تحذفها أثناء فترة التحقق.

### Durable Objects

- Durable Object class: GroupChatDO.
- binding في إعداد Worker الرئيسي: CHAT.
- راجع server/wrangler.jsonc وEnv types وdeploy metadata قبل أي تعديل.
- Namespace Staging السابق أُنهي بعد تصدير حالته والتحقق منها. لا تفترض وجود Namespace منفصل نشط لبيئة staging.
- لا تنفذ عمليات إنشاء/حذف/نقل namespaces ضمن عمل توثيق أو تطوير اعتيادي.

### الخدمات والمسارات

مصادر التنفيذ الأساسية داخل server/src:

- index.ts وrouter.ts: نقطة دخول Worker وتوجيه الطلبات.
- middleware/: المصادقة والتفويض والعضوية.
- lib/: الاستجابة والمعرفات والأدوار والسياسات.
- services/: المحتوى والوسائط والواجبات والاختبارات والفعاليات والحوكمة والمحادثات والتنبيهات والملفات الشخصية وغيرها.
- realtime/: Durable Object وآليات الاتصال اللحظي.
- db/migrations/: مخطط D1 وترحيلاته.

مسارات تحقق معروفة:

- GET /api/v1/health وGET /health: مؤشر الصحة.
- POST /api/v1/auth/register: يدعم ترويسة `Idempotency-Key` الاختيارية لمنع الحسابات المكررة أو الأخطاء الزائفة عند إعادة المحاولة الآمنة.
- GET /api/v1/system/version: بيانات إصدار النظام وdata_generation.
- GET /dashboard/login: صفحة دخول لوحة المالك.
- GET /api/v1/media/:id: وصول مصادق ومقيّد بالعضوية إلى الوسائط العامة المرتبطة بالمحتوى.
- POST /api/v1/media/upload: رفع الصور عبر مسار الوسائط العام وفق تحقق الخادم.

لا تعتبر هذه القائمة مواصفات API كاملة. اقرأ router.ts وservices المناسبة قبل الاعتماد على أي endpoint أو DTO.

## 6. نموذج الوسائط والمرفقات

### الصور العامة للدروس والواجبات

- تخزن bytes في جدول D1 باسم media_blobs.
- حد الرفع العام للصورة هو 1,800,000 بايت.
- يتعرف الخادم على JPEG وPNG وWebP وGIF من byte signatures.
- يحسب SHA-256 لتحديد النسخ المتطابقة ومنع الاعتماد على MIME/filename غير موثوق.
- يسجل uploaded_by ويطبق قواعد ملكية وربط المحتوى والمجموعة.
- قراءة /api/v1/media/:id تتطلب Authorization Bearer token.
- يتحقق الخادم من أن الملف مرتبط بمحتوى صالح وأن الحساب عضو ACTIVE في واحدة من المجموعات المرتبطة، مع استثناءات إدارية/سياقات محددة داخل الكود.
- استجابة الوسائط تستخدم Cache-Control: private, no-store وX-Content-Type-Options: nosniff.

### مرفقات المحادثات

- المحادثات الخاصة والجماعية لها جداول metadata ومسارات وصول خاصة، ولا تعتمد على السماح العام بقراءة media_blobs.
- حد المرفق الحالي 1,800,000 بايت.
- private chat يقبل أنواع الصور المدعومة وPDF وفق القائمة داخل privateChat.ts.
- group chat يقبل JPEG/PNG/WebP/GIF/PDF وaudio/mp4 وفق groupChatAttachments.ts.
- الوصول مقيد بالمشارك أو العضو الفعال والسياسات المرتبطة بالمحادثة/المجموعة.
- الصوت له تحقق إضافي للنوع/المدة؛ لا تعمم هذه السياسة على كل أنواع المرفقات.
- عند تغيير MIME أو سقف الحجم أو سياسة download، حدّث الاختبارات والجداول/الوثائق ذات الصلة.

## 7. خدمة المحاكاة المستقلة

- Worker منفصل: tanweer-simulations.
- Static origin: https://tanweer-simulations.magd.workers.dev/.
- مصدر HTML والكتالوج مستقل عن مستودع Android/API الخاص.
- Android يجلب catalog.json ويخزن نسخة محلية، وينزل simulation HTML عند طلب المستخدم.
- يتم التحقق من المسار وحجم الملف وSHA-256 قبل تثبيت ملف offline.
- الخدمة لا تحتاج D1 schema أو API route أو R2 ضمن التكامل الحالي.
- أصول workers.dev العامة متاحة لمن يملك الرابط حتى لو كان مستودع GitHub الخاص غير عام.
- يوجد follow-up معروف متعلق بإعادة شعار/نسبة PhET داخل تجربة الاختبار؛ لا تصف التوزيع بأنه خالٍ من ملاحظات الحقوق حتى يتم التحقق من إغلاقه.

## 8. الحماية والصلاحيات

- الخادم المرجع النهائي للمصادقة والأدوار والعضويات والتغييرات.
- لا تثق بأي Role أو groupId أو actorId يرسله العميل دون ربطه بالجلسة والتحقق من العضوية.
- SYSTEM_OWNER دور عام لا يُمنح كدور مجموعة.
- مسار Owner Dashboard مستقل عن جلسة Android، ويعتمد على السر التشغيلي المهيأ على Worker. لا تضف قيمة افتراضية ولا تضع السر في Android.
- WebSocket يجب أن يتحقق من الجلسة والعضوية وصلاحيات عمليات المجموعة.
- العمليات الحساسة تحتاج تحققاً من الصلاحية ونطاق المورد وسجلات تدقيق مناسبة.
- لا تضع محتوى المحادثات أو المرفقات أو الرموز في logs.
- لا يوجد ادعاء E2EE؛ صلاحيات القراءة وتخزين الخادم لا تشكل بروتوكول تشفير طرف إلى طرف.

## 9. CI/CD

### Build Android

.github/workflows/build-android.yml:

- PRs وpush إلى main تشغل فحص واختبارات جسر TanBoard عبر Node 24 (`tanboard-bridge-adapter.test.cjs`) ثم Android Unit Tests وتجمع Debug APK وتتحقق منه ثم ترفع artifact.
- تستخدم JDK 21 وNode 24.
- خطوات signed Release مشروطة بحدث workflow_dispatch وبقيمة build_release=true.
- حارس مبكر يرفض أي ref غير refs/heads/main قبل قراءة أسرار التوقيع.
- لا يوجد نشر تلقائي إلى Google Play.

### Server CI

.github/workflows/test-server.yml:

- Node 24.
- npm ci.
- npm audit --audit-level=moderate.
- npm run types.
- npm test.
- Wrangler dry-run لإعداد Worker الرئيسي.
- لا ينشر Worker ولا يطبق D1 migrations.

### Production deploy

.github/workflows/deploy-server.yml:

- workflow_dispatch فقط.
- أول خطوة تعمل من جذر workspace وتتحقق من event=workflow_dispatch وref=refs/heads/main قبل checkout أو Cloudflare credentials.
- يجري فحص الحزم وTypeScript والاختبارات وWrangler dry-run.
- يتحقق من حساب Cloudflare.
- يطبق migrations على قاعدة D1 المرجعية ثم يضبط الأسرار المطلوبة وينشر Worker.
- هذا المسار عالي التأثير: لا تشغله إلا بطلب وموافقة صريحين بعد مراجعة migrations والـdiff والنسخ الاحتياطية.
- لا يوجد deploy تلقائي على push إلى main.

### Other workflows

- generate-books-catalog.yml: يولد كتالوج PDF من GitHub Releases ويكتب catalog.json إلى main باستخدام GITHUB_TOKEN بصلاحية contents:write. افحص trigger ومخرجاته قبل dispatch.
- لا يوجد مسار نشر منفصل لبيئة تجريبية ضمن Workflows النشطة.

## 10. الأوامر والتحقق

### Android على Windows

    .\gradlew.bat testDebugUnitTest
    .\gradlew.bat assembleDebug

مسار Debug APK الافتراضي:
app/build/outputs/apk/debug/app-debug.apk

### Server من مجلد server

    npm ci
    npm run dev
    npm run types
    npm test -- --run
    npx wrangler deploy --dry-run --env=''

الأمر التالي remote migration ولا يستخدم في التحقق المحلي:
npm run db:migrate:prod

قبل أي DB apply:

1. تأكد من اسم قاعدة البيانات وUUID.
2. اقرأ migration list الحية.
3. راجع كل SQL pending بالترتيب.
4. احفظ النسخة الاحتياطية وتحقق من integrity.
5. احصل على موافقة صريحة.
6. تحقق من النتيجة بعد التطبيق.

## 11. الوثائق النشطة والتاريخية

الوثائق النشطة:

- README.md: مدخل المشروع والبدء السريع.
- GPT.md: تعليمات العمل والسياق للمساعد.
- PROJECT_ARCHITECTURE.md: هذا المستند.
- ROADMAP.md: غرض الملف وتعليمات إعداد خارطة جديدة؛ قائمة المراحل محذوفة مؤقتاً عمداً.
- docs/README.md: فهرس الوثائق.
- docs/SIMULATIONS_INTEGRATION.md: خدمة المحاكاة وتكامل Android.
- server/README.md: تطوير الخادم والوسائط والنشر.
- server/vendor/picomatch/UPSTREAM_SECURITY_PATCH.md: حدود التصحيح الأمني.

التقارير القديمة وخطط التنفيذ وسجلات التسليم محفوظة في docs/archive/. هذه الملفات قد تتضمن معلومات صحيحة تاريخياً لكنها لا تصف بالضرورة الفروع أو البيئات أو الاختبارات الحالية.

## 12. إجراءات التغيير

1. ابدأ بقراءة HEAD والفرع والـworking tree.
2. اقرأ الوثائق النشطة وملفات التنفيذ الفعلية.
3. حدد نطاق التغيير ومخاطره قبل التعديل.
4. أضف regression tests أو حدّثها.
5. نفذ الاختبارات المستهدفة ثم مجموعات CI ذات الصلة.
6. نفذ git diff --check وراجع كل الملفات المتغيرة.
7. وثّق الحالة الفعلية، وافصل بين ما نُفذ وما لم يُختبر.
8. لا تنشر Worker أو تطبق migrations أو تغير أسرار/Bindings أو تحذف موارد/فروع أو تثبت APK إلا بعد موافقة صريحة.

**حدود مهمة:** لا يُعتبر نجاح CI قبول جهاز حقيقي. لا تدّعِ تشغيل Emulator أو جهاز فعلي ما لم يحدث ذلك بالفعل. لا تصف إعداد Workflow بأنه Branch Protection. لا تصف worker أو قاعدة رجوع قديمة بأنها بيئة Staging نشطة.
