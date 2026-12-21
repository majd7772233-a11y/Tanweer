# عقد دمج موارد ومشاركة TanBoard في Android

مسار ملفات الويب الأساسية داخل المشروع:

`app/src/main/assets/board/`

## المعمارية الفعلية المنفّذة

### 1. العزل والأمان (بدون `file://` وعزل جسر JS)
- تُحمَّل السبورة المحلية داخل `WebView` رئيسي عبر النطاق الآمن: `https://appassets.androidplatform.net/assets/board/index.html`، ويُربط جسر `window.TanBoardHost` بهذا النطاق المحلي **حصراً**.
- تُفتح خدمة المشاركة الخارجية (`https://spahboard-meeting.ninjascribe.workers.dev/share(.html)`) في `WebView` ثانوي معزول (`TanBoardExternalRoomWebView`) **دون أي `addJavascriptInterface`**، مع تعطيل `databaseEnabled` و`allowFileAccess` و`allowContentAccess` والمحتوى المختلط، وحظر المخططات المحلية والمضيفين المحجوبين.
- يعترض `TanBoardAssetInterceptor` طلبات السبورة المحلية ويقدّم الملفات المثبّتة والمتحقق منها من التخزين الخاص (`filesDir/board-assets/versions/<version>/`) مع دعم HTTP `Range`، ثم يرجع إلى APK عند عدم تنزيل الحزمة.
- يعطَّل فحص `WebView` في نسخ Release (`WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`).
- تم حذف `api-proxy.js` ووظائف الذكاء الاصطناعي ومفاتيح Gemini والبحث الخارجي عبر Pixabay/Unsplash وإعدادات وبقايا Firebase المحلية (`getFirebaseDb`, `firebaseDb`, `_tbNoopDb`, `firebase.initializeApp`, `sapah-board-95e6d`) من الحزمة المحلية.

### 2. خدمة المشاركة الرسمية وبوابة `TanBoardMeetingGateway`
- تعتمد المشاركة الحية رسمياً ودون تعديل على: `https://spahboard-meeting.ninjascribe.workers.dev` (المسار `/share.html?room=<CODE>` الذي يحوّل عبر `307` إلى `/share?room=<CODE>`).
- **محدودية موثّقة بصراحة للخدمة الخارجية**:
  - صفحة `/share?room=<CODE>` الحية تستخدم Firebase Realtime Database الخاص بالخدمة الخارجية ولا تتحقق من رموز JWT الخاصة بتنوير ولا تفرض `VIEW_ONLY` على الخادم الخارجي؛ تبقى واجهة Spahboard المرجع الوحيد لأوضاع المشاركة (`VIEW_ONLY` / `INTERACTIVE` / `COLLABORATIVE`).
  - ترويسة CSP `frame-ancestors` في الخدمة الخارجية لا تشمل `appassets.androidplatform.net`، لذلك يُفتح رابط المشاركة كتنقّل علوي مباشر داخل `TanBoardExternalRoomWebView` وليس داخل `<iframe>`.
- **تدفق المشاركة الرسمي بنقرة واحدة**:
  - يحفظ زر المشاركة اللوحة عبر `saveAndAwait(requestId)` ثم يستدعي `window.TanBoardBridge.startOfficialShare()`.
  - تلتقط الإضافة `roomCode` و`shareUrl` عبر `window.TanBoardHost.onShareRoomCreated(roomCode, shareUrl)` وترسل التسجيل إلى `POST /api/v1/tanboard/gateway/register`.
  - أُزيل المسار البديل الوهمي `createShareSession` وأُزيلت أزرار تغيير الوضع الوهمية (`updateShareMode`) من `TanBoardShareSheet`.
  - عند فشل تسجيل الغرفة لدى تنوير، يُحتفظ بنفس `roomCode` لإعادة المحاولة دون إنشاء غرفة جديدة.
  - يتحقق خادم تنوير من صلاحية المعلم (`teacher_assignments`) وعضوية الشعبة، ويمنع تكرار الغرف أو الاستيلاء على رمز لمستخدم آخر (`409 EXTERNAL_ROOM_CONFLICT`).
  - يستعلم الطلاب دورياً عبر `GET /api/v1/tanboard/rooms/active` وتظهر الغرف النشطة للانضمام بنقرة واحدة عبر `POST /api/v1/tanboard/sessions/:id/join`.
  - يظل جدول `tanboard_ops` ومسار `POST /sessions/:id/ops` ومساعدا `queueAndFlushOp` / `flushPendingOps` للتوافق/التدقيق الاختياري فقط دون أي استدعاء من الواجهة أو كتابة مزدوجة مع Spahboard.

### 3. إدارة الموارد والتنزيل الموحّد عبر `WorkManager`
- Manifest الرسمي: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/manifest.json`.
- قاعدة الموارد: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/`.
- السياسة الافتراضية: **Wi-Fi فقط** (`NetworkType.UNMETERED`) مع خيار صريح للموافقة على بيانات الهاتف (`NetworkType.CONNECTED`).
- `TanBoardResourceWorker` هو المسار **الوحيد** لتنزيل الموارد (لا يوجد `resourceManager.startDownload(...)` موازٍ في الواجهة أو جسر JS).
- يُبثّ التقدم عبر `setProgressAsync` ويُراقَب في الواجهة عبر `observeAllWorkInfos` (`WorkInfo`).
- الإلغاء الكامل يستخدم `cancelAllWorkByTag(TAG_TANBOARD_RESOURCE)`؛ الإيقاف المؤقت يلغي المهمة مع الاحتفاظ بملفات `.part` والاستكمال عبر HTTP `Range` عند الاستئناف.
- تتحقق `getMissingRequiredFiles()` و`getPackSummaries()` من **الوجود + الحجم + `SHA-256`** (مع كاش مؤقت يُبطَل عند التفعيل أو مسح الذاكرة المؤقتة).

### 4. عقد جسر JavaScript (`window.TanBoardHost`)
- الموارد: `getCachedResourceManifest()`, `acceptResourceManifest(json)`, `requestResourcePack(url, optionsJson)`, `getResourceUrl(path)`, `getInstalledPacks()`, `requestPackDownload(packId)`, `openResourceSettings()`.
- السياق والشبكة: `isOnline()`, `getSessionContext()` (لا تُمرَّر أي رموز جلسة أو مفاتيح سرية إلى JavaScript).
- الحفظ المؤكد (`requestId`):
  - `saveBoardStateAsync(requestId, boardId, snapshotJson)` + `reportSaveSkipped(requestId, reason)`.
  - يسجّل `TanBoardSaveCoordinator` كل `requestId` قبل إرسال الحدث إلى JS ويمنع تكراره عبر `putIfAbsent`، ويوفر `awaitSaveRequest(requestId, timeoutMs)`.
  - يُفصل التزام الحفظ المحلي في Room عن فشل المزامنة السحابية الاختيارية (`cloudSyncError`).
  - يُستدعى التفريغ عند الرجوع، تبديل اللوحة، إنشاء لوحة جديدة، `ON_PAUSE`، `onRelease`، وتبديل المستخدم (`ownerId`).
- الحد الموحد لحجم اللقطة (Snapshot): **`512 KiB` (`524,288` بايت)** مطبق بشكل موحد في JavaScript وAndroid وخادم تنوير.
- المشاركة: `requestShareBoard(boardId)` و`onShareRoomCreated(roomCode, shareUrl)`.

### 5. قاعدة البيانات والهجرة والتدقيق
- تخزين محلي في Room (`tanboard_boards` و`tanboard_pending_ops` ضمن `TanweerDatabase` الإصدار 33 مع هجرة محافظة `MIGRATION_32_33`).
- مسارات الخادم في `server/src/services/tanboard.ts` و`server/src/services/tanboardMeetingGateway.ts` والهجرة المحلية `0056_tanboard_boards_and_sharing.sql` (**لا تُطبَّق على D1 البعيد تلقائياً**).
- تدقيق تراخيص جميع الأصول المضمّنة **مؤجَّل** حالياً بقرار مالك المشروع.
