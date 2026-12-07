# Tanweer Backend — Cloudflare Worker, D1 and Durable Objects

هذا الدليل يصف الخادم الرئيسي بعد توحيد API في 6 ديسمبر 2026. أي تغيير تشغيلي يجب أن يراجع الإعدادات الحية قبل التنفيذ.

## 1. المكونات المعتمدة

- Worker الرئيسي: tanweer
- API origin: https://tanweer.magd.workers.dev
- Runtime: TypeScript على Cloudflare Workers.
- قاعدة D1 النشطة: tanweer-staging-db
- Database UUID: 603edee6-c5f7-4158-8256-24b109110ec0
- Durable Object class: GroupChatDO
- Worker binding: CHAT
- SQL migrations: src/db/migrations/
- يوجد 49 ملف migration حتى `0051_auth_idempotency.sql` (تشمل `auth_idempotency_keys` لدعم ترويسة `Idempotency-Key` الاختيارية في `POST /api/v1/auth/register`). اقرأ حالة D1 الحية قبل أي migration.

اسم tanweer-staging-db يحتوي على كلمة staging لأسباب تاريخية فقط؛ هذه قاعدة البيانات النشطة الوحيدة للـAPI الموحد. لا توجد بيئة Worker staging نشطة.

## 2. قاعدة البيانات وخيارات الرجوع

الـWorker الرئيسي مربوط بقاعدة tanweer-staging-db أعلاه.

قاعدة tanweer-db السابقة (UUID: c937c1d8-77dd-4292-a27c-43cf4bd78eae) محفوظة دون ربط كخيار رجوع مؤقت. لا تطبق migrations عليها ولا تحذفها قبل انتهاء فترة التحقق وموافقة صريحة.

مسار migrations في المشروع:

    src/db/migrations/

لا تستنتج حالة قاعدة البيانات من عدد ملفات SQL وحده. قبل كل عملية remote:

1. تحقق من اسم D1 وUUID من مصدر موثوق.
2. اقرأ قائمة migrations المطبقة والمعلقة من Cloudflare.
3. راجع كل ملف pending بالترتيب.
4. تحقق من النسخ الاحتياطية وسلامتها.
5. احصل على موافقة تشغيلية صريحة.
6. تحقق من النتيجة بعد التطبيق.

## 3. تخزين الوسائط والمرفقات

### الصور العامة للدروس والواجبات

- البيانات الثنائية تحفظ في جدول D1 باسم media_blobs كـBLOB.
- الحد الأقصى الحالي لمسار الصورة العام 1,800,000 بايت.
- الأنواع المكتشفة من التوقيع الثنائي: JPEG وPNG وWebP وGIF.
- لا يعتمد الخادم على filename أو MIME المعلن من العميل وحده.
- يحسب الخادم SHA-256 ويستخدمه لكشف النسخ المطابقة.
- يحتفظ السجل بمعرف الرافع وبيانات MIME والحجم والـchecksum.

نقاط API ذات الصلة:

- POST /api/v1/media/upload: رفع صورة بعد المصادقة.
- GET /api/v1/media/:id: قراءة الصورة بعد المصادقة والتحقق من ارتباطها بمحتوى ومجموعة يمكن للحساب الوصول إليهما.

مسار القراءة يتطلب Authorization: Bearer token صالحاً. ويتحقق من وجود ارتباط فعلي للميديا بالمحتوى/الواجب ومن عضوية ACTIVE في مجموعة ذات صلة، مع استثناءات إدارية أو سياقية محددة في الكود. فشل التحقق لا يتحول إلى سماح افتراضي.

استجابة القراءة تستخدم Cache-Control: private, no-store وX-Content-Type-Options: nosniff. لذلك لا تصف صور المستخدمين بأنها ملفات عامة أو ذات Cache دائم.

### مرفقات المحادثات

مرفقات المحادثة الخاصة والجماعية تستخدم مسارات وجداول metadata مخصصة، وتخضع لمصادقة ومشاركة/عضوية المحادثة.

- الحد الأقصى الحالي للمرفق: 1,800,000 بايت.
- المحادثات الخاصة: JPEG وPNG وWebP وGIF وPDF حسب privateChat.ts.
- المحادثات الجماعية: JPEG وPNG وWebP وGIF وPDF وaudio/mp4 حسب groupChatAttachments.ts.
- الملاحظات الصوتية لها تحقق إضافي للنوع والمدة.
- صلاحية التنزيل مرتبطة بالمشارك في المحادثة الخاصة أو العضوية الفعالة وسياسات المجموعة للمحادثة الجماعية.

لا توسّع أنواع الملفات أو حدود الأحجام بتغيير الوثيقة فقط؛ حدّث التحقق في الخادم والاختبارات والـmetadata والعقود المرتبطة. لا تصف الوسائط بأنها مشفرة E2EE أو مخزنة في R2؛ التنفيذ الحالي يستخدم D1 BLOB مع مسارات وصول محكومة.

## 4. التشغيل المحلي

تأكد من وجود Node مطابق لشرط package.json (>=22.12.0) وnpm.

من هذا المجلد:

    npm ci
    npm run dev
    npm run types
    npm test -- --run

يمكن فحص bundle/config دون نشر:

    npx wrangler deploy --dry-run --env=''

استخدم قاعدة Wrangler المحلية للاختبارات والتطوير. لا توجّه تشغيل التطوير المحلي إلى قاعدة بيانات حية، ولا تضع بيانات مستخدمين فعلية في fixtures أو logs.

## 5. أوامر قاعدة البيانات

يوفر package.json الأوامر:

- npm run db:migrate:local — يطبق migrations على D1 المحلية.
- npm run db:migrate:prod — اسم سكربت تاريخي؛ يستهدف tanweer-staging-db باستخدام --remote، أي قاعدة D1 النشطة.

الأمر الثاني عملية remote ذات أثر على بيانات حقيقية. لا تشغله كجزء من npm test أو الفحص المحلي أو توثيق المشروع. لا تطبق migrations على tanweer-db القديمة.

## 6. نشر Production

النشر المعياري يتم من GitHub Actions عبر:

    .github/workflows/deploy-server.yml

الضوابط الحالية:

- Workflow يقبل workflow_dispatch يدوياً فقط.
- أول خطوة تتحقق من GITHUB_EVENT_NAME=workflow_dispatch وGITHUB_REF=refs/heads/main.
- تنفذ خطوة الحارس من جذر Workspace قبل Checkout وقبل أي خطوة تستخدم Cloudflare credentials.
- يجري تحقق ملفات الخادم، npm ci، TypeScript، الاختبارات وWrangler dry-run.
- يتحقق من حساب Cloudflare.
- يطبق migrations على D1 المرجعية.
- يهيئ أسرار Worker المطلوبة وينشر Worker الرئيسي.
- يجري Health check على /api/v1/health.

هذا المسار يغيّر قاعدة البيانات وينشر Worker؛ لذلك لا تطلقه إلا بعد طلب وموافقة صريحة، وقراءة كل migration معلقة ومراجعة النسخة الاحتياطية والـdiff. نجاح CI أو dry-run لا يمنح إذن نشر.

نموذج التطوير المعتمد يستخدم main وحده وفق قرار توحيد التطبيق والخادم؛ لا تنشئ فروع عمل أو بيئات Staging أو تطبيقاً/Worker تجريبياً دون قرار معماري صريح. فرع work/release-readiness تاريخي مدمج بالكامل ولا يُستخدم للتطوير أو النشر. حراس Workflows لا تعادل GitHub Rulesets أو Required Status Checks؛ وقد أعادت بيانات GitHub في 6 ديسمبر 2026 قيمة protected=false للفرعين، فلا تفترض وجود حماية من الدفع المباشر.

### أسرار GitHub التي يستهلكها Workflow

يستهلك workflow أسماء الأسرار التالية دون تضمين قيمها في المستودع:

- CLOUDFLARE_API_TOKEN
- CLOUDFLARE_ACCOUNT_ID
- MAGD_JWT_SECRET

يستخدم إجراء النشر MAGD_JWT_SECRET لتهيئة أسماء Worker secrets المتوقعة في الكود. تحقق من تعريف Workflow واحتياجات runtime قبل أي تغيير، ولا تطبع القيم أو تنقلها إلى ملفات Markdown.

## 7. التحقق بعد النشر

المسارات المعروفة:

- GET /api/v1/health — مؤشر صحة API.
- GET /health — alias لمؤشر الصحة.
- GET /api/v1/system/version — بيانات الإصدار وdata_generation.
- GET /dashboard/login — صفحة دخول لوحة المالك.

اختبار 401 لطلب محمي دون جلسة قد يكون النتيجة المتوقعة؛ لا تعتبره فشلاً في الصحة. اختبارات الكتابة الحقيقية تحتاج حساباً اختبارياً ونطاق صلاحيات محدداً وموافقة منفصلة.

## 8. Worker السابق وخدمة المحاكاة

- Worker السابق tanweer-staging متقاعد؛ endpoint العام يعيد HTTP 410.
- Namespace Durable Object الخاص ببيئة Staging السابقة أُنهي بعد حفظ نسخة تحقق خارج المستودع.
- Worker tanweer-simulations مستقل لتقديم أصول المحاكاة الثابتة، ولا يستخدم D1 أو API هذا الخادم.
- لا تُعد إنشاء بيئة Staging أو تغيير موارد الرجوع بناءً على وثيقة تاريخية قديمة.

## 9. مسارات المصدر

- src/index.ts: دخول Worker وتوجيه بعض الصفحات والمسارات الخاصة.
- src/router.ts: توجيه API.
- src/middleware/: المصادقة والصلاحيات والعضوية.
- src/lib/: المعرّفات والأدوار والاستجابات والسياسات.
- src/services/: منطق المجال والوسائط والمحادثات والبيانات.
- src/realtime/: Durable Objects والاتصال اللحظي.
- src/db/migrations/: مخطط D1 وتاريخه.
- test/: اختبارات Vitest.
- vendor/picomatch/: حزمة مصححة محلياً؛ اقرأ UPSTREAM_SECURITY_PATCH.md لنطاق التصحيح وحدوده.

عند تغيير API أو authorization أو migration أو media contract، أضف اختبارات الانحدار وحدّث الوثائق ذات الصلة في نفس مجموعة التغيير.
