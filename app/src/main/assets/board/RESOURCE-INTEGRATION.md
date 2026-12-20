# عقد دمج موارد TanBoard في Android (محدّث بعد الدمج الكامل)

مسار ملفات الويب الأساسية داخل المشروع:

`app/src/main/assets/board/`

## المعمارية المنفّذة في Tanweer

1. **العزل والأمان (بدون `file://`)**:
   - تُحمَّل السبورة داخل `WebView` عبر النطاق المحلي الآمن: `https://appassets.androidplatform.net/assets/board/index.html`.
   - يعترض `TanBoardAssetInterceptor` جميع الطلبات ويقدّم أولاً الملفات المثبّتة والمتحقق منها من التخزين الخاص (`filesDir/board-assets/versions/<version>/`) مع دعم كامل لـ HTTP `Range`، ثم يرجع إلى الملفات المضمّنة في APK عند عدم تنزيل الحزمة.
   - يعطَّل فحص `WebView` في نسخ Release (`WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`).
   - تم حذف `api-proxy.js` وواجهات ونداءات الذكاء الاصطناعي ومفاتيح Gemini وPixabay وإعدادات Firebase القديمة (`sapah-board-95e6d`) مع الإبقاء على الألعاب والغرف ثلاثية الأبعاد وأدوات الرياضيات والملصقات الثابتة.

2. **إدارة الموارد (`TanBoardResourceManager`)**:
   - Manifest الرسمي: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/manifest.json`.
   - قاعدة الموارد: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/`.
   - السياسة الافتراضية: **Wi-Fi فقط** مع خيار صريح للموافقة على بيانات الهاتف.
   - التنزيل عبر مجلد مؤقت مع دعم الاستئناف (`Range`)، إعادة المحاولة، الإيقاف المؤقت/الإلغاء، التحقق من الحجم و`SHA-256`، ثم التفعيل الذري للإصدار مع الاحتفاظ بالإصدار السابق للرجوع عند الفشل.
   - تنظيف الذاكرة المؤقتة لا يمس سبورات المستخدم المحفوظة في Room.

3. **جسر JavaScript المحدود (`window.TanBoardHost`)**:
   - `getCachedResourceManifest()`, `acceptResourceManifest(json)`, `requestResourcePack(url, optionsJson)`, `getResourceUrl(path)`.
   - `isOnline()`, `getSessionContext()`, `saveBoardState(boardId, snapshotJson)`, `loadBoardState(boardId)`, `openResourceSettings()`, `getInstalledPacks()`, `requestPackDownload(packId)`, `requestShareBoard(boardId)`.
   - لا يتم تمرير أي رموز جلسة أو مفاتيح سرية إلى JavaScript مطلقاً.

4. **الحفظ والمشاركة (Offline-First + خادم Tanweer)**:
   - تخزين محلي في Room (`tanboard_boards` و`tanboard_pending_ops` ضمن `TanweerDatabase` الإصدار 33 مع هجرة محافظة `MIGRATION_32_33`).
   - مسارات الخادم داخل `server/src/services/tanboard.ts` والهجرة `0056_tanboard_boards_and_sharing.sql` مرتبطة بصلاحيات `teacher_assignments` و`group_members` مع أوضاع `VIEW_ONLY` و`INTERACTIVE` و`COLLABORATIVE` واكتشاف تعارضات الإصدار.
