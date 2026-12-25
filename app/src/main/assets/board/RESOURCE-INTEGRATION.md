# عقد دمج موارد ومشاركة TanBoard في Android

مسار ملفات الويب الأساسية داخل المشروع:

`app/src/main/assets/board/`

## المعمارية الفعلية المنفّذة

### 1. العزل والأمان وسياسة المضيفين المنفصلة
- تُحمَّل السبورة المحلية داخل `WebView` رئيسي عبر النطاق الآمن: `https://appassets.androidplatform.net/assets/board/index.html`، ويُربط جسر `window.TanBoardHost` بهذا النطاق المحلي **حصراً**.
- تُبقي `TanBoardPathPolicy.isBlockedHost(host)` جميع مضيفي الذكاء الاصطناعي وPixabay وFirebase/RTDB المحليين محجوبين داخل `WebView` المحلي.
- تُفتح خدمة المشاركة الخارجية (`https://spahboard-meeting.ninjascribe.workers.dev/share(.html)`) في `WebView` ثانوي معزول (`TanBoardExternalRoomWebView`) **دون أي `addJavascriptInterface`**، مع تعطيل `databaseEnabled` و`allowFileAccess` و`allowContentAccess` والمحتوى المختلط.
- تستخدم `TanBoardExternalRoomWebView` قائمة سماح HTTPS صارمة افتراضية الرفض عبر `TanBoardPathPolicy.isAllowedExternalRoomResource(scheme, host)` (و`isBlockedHostForExternalRoom(host)`)، وتسمح فقط بـ `spahboard-meeting.ninjascribe.workers.dev` و`sapah-board-95e6d-default-rtdb.firebaseio.com` عبر HTTPS، مع حجب كل المضيفين أو البروتوكولات الأخرى بـ `403`.
- يعرض شريط الغرفة الخارجية حالات تحميل الصفحة بصراحة (`جارٍ التحميل` / `تم تحميل الصفحة` / `خطأ في التحميل` + زر إعادة تحميل) دون الادعاء بتأكيد المزامنة الحية لمجرد تحميل الرابط.
- يعترض `TanBoardAssetInterceptor` طلبات السبورة المحلية ويستدعي `resolveVerifiedInstalledFile(relativePath)` الذي يتحقق من **وجود الملف في manifest + الحجم الدقيق + `SHA-256`** قبل تقديم أي ملف من التخزين الخاص، وإلا يعود إلى أصول APK المدمجة أو `404` (لا يقدّم `.part` أو ملفات staging أبداً).
- يعطَّل فحص `WebView` في نسخ Release (`WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`).

### 2. خدمة المشاركة الرسمية، استقلالية اللقطات، وعدم تكرار الأوضاع
- تعتمد المشاركة الحية رسمياً ودون تعديل على: `https://spahboard-meeting.ninjascribe.workers.dev` (المسار `/share.html?room=<CODE>` الذي يحوّل عبر `307` إلى `/share?room=<CODE>`).
- **الحدود الموثّقة بصراحة**:
  - **استقلالية اللقطات**: غرفة Spahboard الخارجية مستقلة تماماً عن لقطات السبورة المحلية في Room (`snapshotJson`). لا يتم تصدير أو استيراد `snapshotJson` تلقائياً إلى Spahboard.
  - **سلطة الأوضاع**: واجهة Spahboard هي المرجع الوحيد لأوضاع المشاركة (`VIEW_ONLY` / `INTERACTIVE` / `COLLABORATIVE`). الهجرة المحلية `0057_tanboard_nullable_external_mode.sql` تجعل عمود `tanboard_share_sessions.mode` قابلاً لـ `NULL`، ولا يرسل تنوير أو يعرض أو يفرض `mode` للغرف الخارجية.
  - **دورة حياة التسجيل مقابل الغرفة الخارجية**: مهلة الـ 4 ساعات تنطبق على ظهور الرابط في قوائم طلاب تنوير فقط؛ وإغلاق/إزالة الرابط من تنوير يُخفيه من القوائم فقط ولا يُغلق الغرفة داخل Spahboard؛ ويعرض `registrationCount` عدد طلبات الانضمام المسجّلة في تنوير فقط (وليس حضوراً حياً).
  - **إزالة المسار الاحتياطي القديم**: يعرض `TanBoardBoardsSheet` حصراً `activeRooms.filter { it.hasExternalRoom }` مع حالات تحميل/فراغ/خطأ+إعادة محاولة (دون `sharedSessions` الاحتياطية، ودون فتح لقطة محلية عند غياب `externalShareUrl`).
- **استعادة التسجيل المعلّق**:
  - يحفظ `TanBoardPendingRegistrationStore` بيانات `(ownerId, boardId) → (roomCode, shareUrl, lastError)` محلياً لاستعادة **نفس** الرمز بعد إعادة إنشاء الشاشة أو إعادة تشغيل التطبيق، مع أزرار صريحة لإعادة المحاولة أو الإلغاء (ودون تسجيل رموز الغرف في السجلات).
  - يتحقق `triggerOneTapOfficialShare()` من قيمة إرجاع `evaluateJavascript` (`"true"`) مع مهلة 4 ثوانٍ لالتقاط `onShareRoomCreated`.

### 3. إدارة الموارد والتنزيل عبر `WorkManager` (لكل حزمة على حدة)
- Manifest الرسمي: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/manifest.json`.
- قاعدة الموارد: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/`.
- السياسة الافتراضية: **Wi-Fi فقط** (`NetworkType.UNMETERED`) مع خيار صريح للموافقة على بيانات الهاتف (`NetworkType.CONNECTED`).
- `TanBoardResourceWorker` هو المسار **الوحيد** (المسار المباشر `TanBoardResourceManager.startDownload` مُوسَم `@Deprecated`).
- لكل حزمة **اسم WorkManager فريد مستقل** (`buildUniqueWorkName`) و**وسم مستقل** (`buildPackTag`) حتى لا يؤدي إلغاء حزمة أو فشلها إلى إلغاء الحزم الأخرى، ولا تتسبب `KEEP` في إسقاط `CORE` عند نشاط حزمة اختيارية.
- يقفل `TanBoardResourceManager.GLOBAL_OP_LOCK` عمليات الملفات والتفعيل (`stage-${version}-${packKey}` وتنشيط الإصدار والتنظيف) لمنع أي تعارض بين Workers متزامنين.
- تُمرَّر سياسات `ExistingWorkPolicy` (`KEEP` و`REPLACE` و`APPEND` و`APPEND_OR_REPLACE`) كما طُلبت دون تحويل قسري.
- يميّز `workInfoToProgress` بين `QUEUED` و`WAITING_FOR_WIFI` و`RETRYING` و`DOWNLOADING` و`VERIFYING` و`PAUSED` و`CANCELLED` و`FAILED`، وتعرض `TanBoardResourceSheet` جميع مهام `WorkInfo` النشطة والمنتظِرة والفاشلة والمتوقفة مؤقتاً.
- يُحفظ `pausedPackId` في `SharedPreferences`.
- تعيد `enqueueDownloadOutcome` نتيجة صريحة عبر `EnqueueResult` (`Enqueued` / `AlreadyScheduled` / `Ignored` / `Failed`) دون ابتلاع أخطاء `WorkManager` أو إظهار رسالة جدولة جديدة لمهمة موجودة مسبقاً.
- يفصل `TanBoardResourceManager` مجلد الكاش `boardCacheDir` (`filesDir/board-assets/cache/`) عن مجلد التنزيل المؤقت `tempDir` (`stage-*` / `.part`)، وتطلب `TanBoardResourceSheet` تأكيداً وتنتظر `awaitAllStopped(context)` قبل التنظيف تحت `GLOBAL_OP_LOCK` مع حماية ملفات أي حزمة نشطة.

### 4. عقد جسر JavaScript (`window.TanBoardHost`) وتأكيد الحفظ
- يُحدَّث سياق الجسر داخل `TanBoardScreen` عبر `rememberUpdatedState` حتى لا يبقى `ownerId` أو `userRole` أو `activeBoard` قديماً بعد تبديل الحساب أو الدور أو اللوحة.
- يستخدم `requestId` معرّف `UUID.randomUUID()` كاملاً.
- يحتفظ `TanBoardSaveCoordinator` بذاكرة محدودة `recentAcks` ويكمل `Deferred` قبل الإزالة من `inFlight`، ويعيد `SaveAck.Failed(..., "SAVE_TIMEOUT")` بدلاً من `null` عند المهلة.
- يحمل `SaveAck` و`pendingSaves` في `tanboard-bridge-adapter.js` قيمة `boardId` حتى لا يصفّر ACK متأخر حالة `state.dirty` للوحة مختلفة.
- يُؤكَّد الحفظ المحلي في Room فورياً قبل المزامنة السحابية الخلفية، مع حالات منفصلة (`LOCAL_SAVED` / `CLOUD_SYNCED` / `CLOUD_PENDING` / `CONFLICT`).
- الحد الموحد لحجم اللقطة (Snapshot): **`512 KiB` (`524,288` بايت)**.

### 5. قاعدة البيانات والهجرة والتدقيق
- تخزين محلي في Room (`tanboard_boards` و`tanboard_pending_ops` ضمن `TanweerDatabase` الإصدار **33** مع هجرة محافظة `MIGRATION_32_33`).
- مسارات الخادم في `server/src/services/tanboard.ts` و`server/src/services/tanboardMeetingGateway.ts` مع الهجرتين المحليتين `0056_tanboard_boards_and_sharing.sql` و`0057_tanboard_nullable_external_mode.sql` (**إجمالي 55 ملف SQL محلياً؛ لا تُطبَّق على D1 البعيد تلقائياً**).
- تدقيق تراخيص جميع الأصول المضمّنة **مؤجَّل** حالياً بقرار مالك المشروع.
