# عقد دمج موارد ومشاركة TanBoard في Android

مسار ملفات الويب الأساسية داخل المشروع:

`app/src/main/assets/board/`

## المعمارية الفعلية المنفّذة

### 1. العزل والأمان (بدون `file://`)
- تُحمَّل السبورة داخل `WebView` عبر النطاق المحلي الآمن: `https://appassets.androidplatform.net/assets/board/index.html`.
- يعترض `TanBoardAssetInterceptor` جميع الطلبات ويقدّم أولاً الملفات المثبّتة والمتحقق منها من التخزين الخاص (`filesDir/board-assets/versions/<version>/`) مع دعم كامل لـ HTTP `Range`، ثم يرجع إلى الملفات المضمّنة في APK عند عدم تنزيل الحزمة.
- يعطَّل فحص `WebView` في نسخ Release (`WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`).
- تم حذف `api-proxy.js` وواجهات ونداءات الذكاء الاصطناعي ومفاتيح Gemini وPixabay وإعدادات Firebase المحلية القديمة (`sapah-board-95e6d`) من الحزمة المحلية، مع تحويل استيراد الأسئلة النصية في لعبة المليون إلى استيراد نصي يدوي دون أي إشارات للذكاء الاصطناعي.

### 2. خدمة المشاركة الرسمية وبوابة `TanBoardMeetingGateway`
- تعتمد المشاركة الحية رسمياً على خدمة: `https://spahboard-meeting.ninjascribe.workers.dev` (المسار `/share.html?room=<CODE>` الذي يحوّل عبر `307` إلى `/share?room=<CODE>`).
- **محدودية موثّقة بصراحة للخدمة الخارجية**:
  - صفحة `/share?room=<CODE>` الحية تستخدم Firebase Realtime Database (`sapah-board-95e6d-default-rtdb.firebaseio.com`) ولا تتحقق من رموز JWT الخاصة بتنوير ولا تفرض `VIEW_ONLY` على الخادم الخارجي.
  - ترويسة CSP `frame-ancestors` في الخدمة الخارجية لا تشمل `appassets.androidplatform.net`، لذلك يُفتح رابط المشاركة كتنقّل علوي مباشر (top-level) داخل `WebView` وليس داخل `<iframe>`.
- **دور بوابة تنوير (`server/src/services/tanboardMeetingGateway.ts`)**:
  - تلتقط الإضافة `src/tanboard-bridge-adapter.js` رمز الغرفة تلقائياً عند إنشائه وترسله عبر `window.TanBoardHost.onShareRoomCreated(roomCode, shareUrl)`.
  - يتحقق خادم تنوير من صلاحية المعلم (`teacher_assignments`) وعضوية الشعبة ويستمد اسم المعلم والشعبة من قاعدة البيانات مباشرة (لا يثق بأي أسماء/أدوار يرسلها JavaScript).
  - يمنع تكرار الغرف النشطة أو الاستيلاء على رمز غرفة لمستخدم آخر (`409 EXTERNAL_ROOM_CONFLICT`) وينهي صلاحية الغرف المنتهية (`EXPIRED`).
  - يستعلم الطلاب دورياً عبر `GET /api/v1/tanboard/rooms/active` وتظهر الغرف النشطة (عنوان السبورة، المعلم، الشعبة، الحالة) دون كشف رمز الغرفة الخام، ثم ينضم الطالب **بنقرة واحدة دون كتابة رمز** عبر `POST /api/v1/tanboard/sessions/:id/join`.
  - يظل جدول `tanboard_ops` سجلاً تدقيقياً/اختيارياً على الخادم وليس نظام مزامنة موازياً لخدمة المشاركة الحية.

### 3. إدارة الموارد والتنزيل في الخلفية (`WorkManager`)
- Manifest الرسمي: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/manifest.json`.
- قاعدة الموارد: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/`.
- السياسة الافتراضية: **Wi-Fi فقط** (`NetworkType.UNMETERED`) مع خيار صريح للموافقة على بيانات الهاتف (`NetworkType.CONNECTED`).
- عند دخول TanBoard يتحقق `TanBoardResourceWorker` من الملفات الإلزامية المفقودة (`assets/quran.json` و`assets/quran_insight_bundle.json`) ويجدول تنزيلها في الخلفية (`ExistingWorkPolicy.KEEP`) بحيث تستمر عند إغلاق التطبيق أو إعادة التشغيل.
- التنزيل يتم في مجلد مؤقت مع دعم `Range`، التحقق من الحجم و`SHA-256`، التفعيل الذري، والاحتفاظ بالإصدار السابق للرجوع عند الفشل. تنظيف الذاكرة المؤقتة لا يمس سبورات المستخدم المحفوظة في Room.

### 4. عقد جسر JavaScript (`window.TanBoardHost`)
- الموارد: `getCachedResourceManifest()`, `acceptResourceManifest(json)`, `requestResourcePack(url, optionsJson)`, `getResourceUrl(path)`, `getInstalledPacks()`, `requestPackDownload(packId)`, `openResourceSettings()`.
- السياق والشبكة: `isOnline()`, `getSessionContext()` (لا تُمرَّر أي رموز جلسة أو مفاتيح سرية إلى JavaScript).
- الحفظ المؤكد (Ack-Based):
  - `saveBoardStateAsync(requestId, boardId, snapshotJson)` + `reportSaveSkipped(requestId, reason)`.
  - يُنفَّذ الحفظ عبر `TanBoardSaveCoordinator` بنطاق تطبيق مستقل (لا يُلغى عند إغلاق الشاشة)، ولا يظهر «تم الحفظ» إلا بعد التزام Room وإرسال `window.TanBoardBridge.onSaveAck(requestId, ok, error)`.
- الحد الموحد لحجم اللقطة (Snapshot): **`512 KiB` (`524,288` بايت)** مطبق بشكل موحد في JavaScript وAndroid وخادم تنوير.
- المشاركة: `requestShareBoard(boardId)` و`onShareRoomCreated(roomCode, shareUrl)`.

### 5. قاعدة البيانات والهجرة
- تخزين محلي في Room (`tanboard_boards` و`tanboard_pending_ops` ضمن `TanweerDatabase` الإصدار 33 مع هجرة محافظة `MIGRATION_32_33`).
- مسارات الخادم في `server/src/services/tanboard.ts` و`server/src/services/tanboardMeetingGateway.ts` والهجرة المحلية `0056_tanboard_boards_and_sharing.sql` (**لا تُطبَّق على D1 البعيد تلقائياً**).
