# عقد التحقق واستعادة لقطات TanBoard | TanBoard Snapshot Restore Contract

> يوثّق هذا المرجع العقد المشترك بين طبقة Android (`TanBoardSnapshotCodec.kt`, `TanBoardLoadGuard.kt`, `TanBoardScreen.kt`) وطبقة WebView (`app/src/main/assets/board/src/tanboard-bridge-adapter.js`) لحفظ واستعادة وتفريغ لوحات السبورة التفاعلية دون تسرّب بيانات أو إقرارات نجاح كاذبة.

## 1. المخطط المقبول للقطة السبورة (Snapshot Schema)

تُفحص كل لقطة خام عبر مسار موحّد في Kotlin (`TanBoardSnapshotCodec.validateSnapshotJson`) وJavaScript (`validateSnapshotObject` في `tanboard-bridge-adapter.js`):

- **كائن JSON مفرد فقط**: يُقبل كائن JSON واحد فقط (دون نصوص أو رموز لاحقة `TRAILING_DATA`)؛ تُرفض السلاسل الفارغة (`EMPTY_JSON` / `EMPTY_SNAPSHOT`)، وقيمة `"null"` (`NULL_SNAPSHOT`)، والمصفوفات/القيم الأولية جذرياً، وJSON المعطوب (`INVALID_JSON`).
- **الكائن الفارغ `{}`**: صالح حصراً كإشارة صريحة لتفريغ اللوحة الحالية وإعادة تهيئتها فعلياً (`resetBoardState`)؛ وليس عملية فارغة (`no-op`).
- **المفاتيح المسموحة (`ALLOWED_TOP_LEVEL_KEYS`)**:
  `pages`, `currentPageIndex`, `objects`, `pdfSlides`, `currentSlideIndex`, `storageKey`, `raw`, `strokes`, `shapes`, `version`, `viewport`, `background`, `backgroundPdfData`, `todoList`, `honorBoard`, `encouragementGames`, `title`, `updatedAt`. أي مفتاح خارج هذه القائمة يُرفض فوراً (`UNKNOWN_FIELD`).
- **الحقول القابلة للقيمة `null` (`NULLABLE_KEYS`)**:
  `backgroundPdfData`, `todoList`, `honorBoard`, `encouragementGames` فقط. بقية الحقول (بما فيها `pages`, `objects`, `pdfSlides`, `strokes`, `shapes`, `storageKey`, `raw`) غير قابلة للـ`null` وتُرفض فوراً (`NULL_FIELD`).
- **المتطلبات البنيوية**: يجب أن يحتوي الكائن غير الفارغ إما على غلاف تخزين مكتمل (`storageKey` + `raw`) أو على مفتاح بنيوي واحد على الأقل من: `pages`, `objects`, `pdfSlides`, `strokes`, `shapes` (`MISSING_STRUCTURAL_KEY`).

## 2. قواعد الأعداد والحدود المشتركة بين Kotlin وJS

| الحقل | النوع والحد الموحّد | ملاحظات التوافق |
|---|---|---|
| `currentPageIndex`, `currentSlideIndex` | عدد منتهٍ غير سالب بلا كسر في النطاق `[0, 2147483647]` (`Int.MAX_VALUE`) | تُقبل الأعداد الصحيحة المرمّزة كـ`0.0` أو `1.0` (`floor(v) == v`)، وتُرفض السوالب مثل `-1` / `-1.0`، والكسور مثل `1.5`، والقيم المتجاوزة للحد مثل `2147483648` أو `1e30` أو النصوص/المنطقيات. |
| `updatedAt` | عدد صحيح غير سالب في النطاق `[0, 9007199254740991]` (`Number.MAX_SAFE_INTEGER`) | يطابق طوابع الميلي-ثانية مع منع الكسور أو تجاوز `MAX_SAFE_INTEGER`. |
| `version` | نص أو عدد منتهٍ ضمن `[-9007199254740991, 9007199254740991]` | تُرفض القيم غير المنتهية أو المتضخمة مثل `1e30`. |

## 3. عقد غلاف التخزين المحلي (`storageKey` / `raw`)

- **المفاتيح المسموحة حصراً (`ALLOWED_STORAGE_KEYS` / `BOARD_LOCAL_STORAGE_KEYS`)**:
  `tanboard_pages`, `sapah_board_pages`, `boardState` فقط.
- **التحقق الصارم قبل التفريغ**:
  - يجب أن يكون `storageKey` واحداً من المفاتيح المسموحة الثلاثة، و`raw` نصاً غير فارغ يمثل JSON مفرداً صالحاً (ليس `"null"` ولا قيماً أولية ولا معطوباً).
  - إذا كان JSON داخل `raw` كائناً فيجب أن يطابق مخطط اللقطة مع منع تداخل أغلفة التخزين (`allowStorageWrapper = false`).
  - إذا كان مصفوفة فيجب أن يكون كل عنصر فيها كائن JSON صريح (`isPlainObject` / `JSONObject`) لدعم بيانات الصفحات مثل `[]` أو `[{...}]`.
- **الالتقاط (`captureBoardSnapshot`)**: يلتزم بقائمة `BOARD_LOCAL_STORAGE_KEYS` نفسها ويتجاهل أي قيمة تالفة في `localStorage`.
- **ترتيب فك الغلاف والتحميل (`unwrapSnapshot`)**: عند وجود غلاف `{ storageKey, raw }` يتم استخراج `effectiveRaw` و`effectiveParsed` **قبل** تمرير البيانات إلى `stateManager.loadProjectState()` أو `deserialize()` أو مسارات fallback، وفي مسار `localStorage` يُتحقق من مطابقة `localStorage.getItem(storageKey) === storageRaw`.

## 4. شروط الإقرار (`onBoardLoadAck`) وقفل الحفظ والتراجع الكامل والتسلسل المتزامن

- **التحقق قبل أي تعديل للحالة (`parseAndValidateSnapshotInput`)**: لا تتغير `state.boardId` ولا `loadEpoch` ولا `activeLoadSession` ولا تُمسح مؤقتات إعادة المحاولة إلا بعد اجتياز التحقق البنيوي للّقطة المستهدفة. إذا وصلت لقطة غير صالحة أثناء وجود تحميل غير متزامن قيد التنفيذ، تُرفض اللقطة غير الصالحة وحدها بإقرار `ok = false` دون إفساد الجلسة الجارية أو فقدان سياق التراجع الأصلي.
- **تسلسل المعاملات غير المتزامنة وضمان ACK واحد**:
  - يفرض `markAndCheckAcked(requestId)` داخل `notifyHostLoadAck()` إرسال إقرار واحد على الأكثر لكل `requestId`.
  - إذا وصل طلب استعادة أو تفريغ صالح أثناء انتظار `Promise` نشطة (`inFlightAsyncPromise`)، تُعلَّم الجلسة السابقة بـ`cancelled = true` ويُستدعى `stateManager.cancelLoad(requestId)` عند توفره وتُرسل لها `ok = false` (`LOAD_SUPERSEDED`) مرة واحدة، ويُجدوَل الطلب الجديد داخل `queuedTransaction` مع **الاحتفاظ بسياق التراجع الأصلي** (`originalRollback`) للوحة السابقة `A`، ولا يُنفَّذ إلا بعد انتهاء `Promise` الجلسة السابقة وتصفير أي تعديل جزئي خلّفته.
- **فحص نتائج المحرك والتحقق العميق بعديّاً (`verifyRestoredState`)**:
  - في `applyRestoreNow()` يُعد أي استثناء، أو إرجاع `false` متزامن، أو `Promise.resolve(false)`، أو رفض `Promise` فشلاً صريحاً.
  - تتحقق `verifyRestoredState()` باستخدام مقارنة بنيوية معيارية (`canonicalEqual` بترتيب مفاتيح ثابت مع استثناء الحقول العابرة فقط: `isRendered`, `canvas`, `imageElement`, `editing`, والمفاتيح المبدوءة بـ`_`) وتتحقق من **فرادة المعرفات** (`DUPLICATE_OBJECT_ID`, `DUPLICATE_SLIDE_ID`, `DUPLICATE_PAGE_ID`) وصحة نوع العناصر (`INVALID_RESTORED_ELEMENT`) ومحتوى `objects`, `pdfSlides`, `pages`, `window.pages`, `currentSlideIndex`, `currentPageIndex`, و`viewport`, `background`, `backgroundPdfData`, `todoList`, `honorBoard`, `encouragementGames` عند وجودها على المحرك.
- **التراجع المستقل الكامل عند فشل التحميل أو التصفير (`executeResetWithRollback` + `rollbackBoardState`)**:
  - تُلتقط نسخة رجوع عميقة (`captureRollbackContext`) تشمل: `smSnapshot`، جميع خصائص `window.stateManager` الذاتية القابلة للتسلسل (`smOwnProps` مثل `viewport`, `background`, `todoList`, `honorBoard`, `encouragementGames`, والحقول المخصصة)، خصائص `sm.sm` و`sm.cm`، مراجع `pdfDoc` / `_pdfDoc` / `pdfDocument`، `window.pages` و`window.currentPageIndex`، مفاتيح `localStorage`، `boardId`، و`dirty`.
  - تُوحِّد `executeResetWithRollback()` مسارات التفريغ الثلاثة (`{}` الفارغ، `tanboard:reset-board`، و`tanboard:load-board` عند `reset = true`)، فإذا فشل `resetBoardState()` لأي سبب تستدعي `rollbackBoardState()` مباشرةً، وتتحقق بعدياً عبر `verifyRollbackRestored()` من عودة كامل الحالة السابقة قبل إرسال الإقرار.
  - في حالات فشل المحمّل أو التفريغ، يُستخدم مسار الاستعادة المستقل (`skipSmLoadMethod = true`) لعدم الاعتماد على المحمّل المتعطل؛ وفي حال استدعاء محمّل غير متزامن أثناء تراجع آخر، يُنتظر اكتمال الـ`Promise` والتحقق قبل إرسال ACK النهائي.
  - يبقى الحفظ مقفلاً (`state.saveBlocked = true` وفي Android داخل `TanBoardLoadGuard`) عند أي فشل أو تراجع. وإذا فشل التحقق من التراجع نفسه، يُرسل حدث `tanboard:rollback-failed` مع رمز خطأ صريح `ROLLBACK_FAILED:<reason>` ولا يُسمح بحفظ حالة جزئية فوق اللوحة الأصلية.
  - لا يُرسل `ok = true` ولا يُفتح الحفظ إلا بعد التحقق الفعلي من نجاح التحميل أو التفريغ.

## 5. التحقق من التفريغ الكامل وإلغاء مؤقتات إعادة المحاولة

- تتحقق `verifyBoardStateEmpty()` من فراغ ونوع كل الحاويات المتوقعة: `sm.objects`, `sm.pdfSlides`, `sm.undoStack`, `sm.redoStack`, `sm.history`, `sm.selectedObject`, `sm.backgroundPdfData`, مراجع ملفات PDF (`sm.pdfDoc`, `sm._pdfDoc`, `sm.pdfDocument` عبر `STATE_MANAGER_PDF_DOC_NOT_NULL`), `sm.sm.objects`, `sm.sm.selectedObject`, `window.pages`, `window.currentPageIndex`, ومفاتيح `localStorage` المخصصة، إضافة إلى `state.dirty === false`, `state.saving === false`, `pendingSaves`, والمؤقتات.
- أي حقل معرّف بنوع فاسد (مثل كائن بدلاً من مصفوفة في `sm.sm.objects` أو نص بدلاً من مصفوفة في `window.pages`) لا يُستبدل بصمت بل يُسجَّل كـ`*_INVALID_TYPE` ويُفشل التفريغ لحماية سلامة العزل.
- تُتتبّع جميع مؤقتات `setTimeout` (`activeRestoreTimeoutIds`) ومؤقت `restoreRetryTimer` وتُلغى كلها في `clearRestoreTimers()` عند التفريغ أو عند بدء جلسة تحميل جديدة، مع حارس `loadEpoch` وجلسة `activeLoadSession` و`requestId` لمنع أي مؤقت قديم أو `Promise` متأخر من الكتابة فوق لوحة أحدث.

## 6. اختبارات الانحدار والتكامل مع CI

- **اختبارات JavaScript (Node 24 داخل `.github/workflows/build-android.yml`)**:
  `node --check app/src/main/assets/board/src/tanboard-bridge-adapter.js && node app/src/test/js/tanboard-bridge-adapter.test.cjs`
  وتغطّي **15 مجموعة سيناريو فعلية**:
  1. فشل `clear()` و`reset()` في `resetBoard` والمسارات الثلاثة للتفريغ.
  2. فشل `localStorage.removeItem()` ومنع إرسال `ok: true`.
  3. بقاء العناصر أو `undoStack` أو فساد نوع `sm.sm.objects` و`window.pages`.
  4. رفض اللقطات التالفة والمخططات غير الصالحة دون مسح اللوحة `A`، ثم التفريغ الصريح بـ`{}`.
  5. قبول مخرجات `StateManager.saveProjectState()` والأعداد الصحيحة العشرية (`0.0`, `1.0`).
  6. انتقال `A -> B فارغة` دون تسرّب بيانات.
  7. فشل `loadProjectState` متزامناً و`Promise.resolve(false)` و`Promise.reject` والتحميل الجزئي و`deserialize(false)`.
  8. فك غلاف التخزين قبل الاستعادة والتحقق من `localStorage` وتجاهل القيم التالفة عند الالتقاط.
  9. حارس مؤقتات إعادة المحاولة و`loadEpoch` لمنع الكتابة القديمة فوق اللوحة الأحدث.
  10. عدم تعديل `state.boardId` عند وصول `tanboard:load-board` بـJSON تالف.
  11. **(P1.1)** التراجع الكامل لمحتوى اللوحة `A` عند فشل التفريغ الجزئي عبر جميع المسارات الثلاثة (`{}`, `tanboard:reset-board`, `tanboard:load-board reset:true`)، فشل التحقق بعد المسح الجزئي، وإصدار `ROLLBACK_FAILED:*` و`tanboard:rollback-failed` عند فشل التراجع نفسه.
  12. **(P1.2)** سباقات التحميل غير المتزامن: `A -> B pending -> C invalid -> reject B`، `A -> B pending -> C valid -> resolve B late` (مع `cancelLoad` و`LOAD_SUPERSEDED`)، `A -> B pending -> tanboard:reset-board`، `A -> B pending -> tanboard:load-board(reset:true)` الفاشل مع استرجاع `A`، وفشل `C` المؤجَّلة مع استرجاع `A`، وضمان ACK واحد لكل طلب.
  13. **(P1.3)** استعادة كاملة مستقلة لخصائص `StateManager` الإضافية (`viewport`, `background`, `todoList`, `honorBoard`, `encouragementGames`, `customField`, `pdfDoc`, `sm`, `cm`, `localStorage`, `pages`) عند رمي `loadProjectState`/`deserialize` أو `Promise.resolve(false)` أو `Promise.reject` أو فشل التحقق بعد تحميل جزئي.
  14. **(P2.4)** رفض اختلاف النص أو الإحداثيات/التحويل أو محتوى الصفحات والشرائح أو المعرفات المكررة أو العناصر التالفة أو اختلاف `viewport`/`background`، مع قبول الحقول العابرة واختلاف ترتيب المفاتيح.
  15. **(P2.5)** رفض بقاء `pdfDoc` أو `_pdfDoc` أو `pdfDocument` غير فارغة (`STATE_MANAGER_PDF_DOC_NOT_NULL`).
- **اختبارات Android JVM**:
  `./gradlew :app:testDebugUnitTest --console=plain` (وبالأخص `TanBoardGatewayAndAckSaveTest.kt` و`LibraryCatalogIntegrationTest.kt`).
