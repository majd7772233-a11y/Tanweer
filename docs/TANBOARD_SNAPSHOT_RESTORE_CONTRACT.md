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

## 4. شروط الإقرار (`onBoardLoadAck`) وقفل الحفظ والتراجع (`Rollback`)

- **ترتيب التبديل**: لا تتغير `state.boardId` ولا تبدأ عملية تفريغ اللوحة السابقة إلا بعد اجتياز التحقق البنيوي للّقطة المستهدفة (وينطبق ذلك على `restoreBoardSnapshot()` وأحداث `tanboard:load-board` و`tanboard:reset-board`).
- **فحص نتائج المحرك والتحقق بعديّاً**:
  - في `applyRestoreNow()` يُعد أي استثناء، أو إرجاع `false` متزامن، أو `Promise.resolve(false)`، أو رفض `Promise` فشلاً صريحاً.
  - بعد انتهاء `loadProjectState()` أو `deserialize()` أو مسارات التعيين المباشر، تتحقق `verifyRestoredState()` من أن العناصر والشرائح/الصفحات المطلوبة استُعيدت فعلياً ولم يحدث تحميل جزئي.
- **القفل والتراجع عند الفشل (`failLoadSession` + `rollbackBoardState`)**:
  - يبقى الحفظ مقفلاً (`state.saveBlocked = true` وفي Android داخل `TanBoardLoadGuard`) طوال التحميل وعند أي فشل، وتعيد `saveBoard()` رفضاً (`BOARD_SAVE_LOCKED`).
  - قبل مسح اللوحة السابقة تُلتقط نسخة رجوع (`captureRollbackContext`)، وعند فشل التحميل أو التصفير تُستعاد حالة اللوحة السابقة ومفاتيحها ومعرفها مع إبقاء قفل الحفظ وإرسال إقرار `onBoardLoadAck(..., ok = false, errorCode)`.
  - لا يُرسل `ok = true` ولا يُفتح الحفظ إلا بعد التحقق الفعلي من نجاح التحميل أو التفريغ.

## 5. التحقق من التفريغ الكامل وإلغاء مؤقتات إعادة المحاولة

- تتحقق `verifyBoardStateEmpty()` من فراغ ونوع كل الحاويات المتوقعة: `sm.objects`, `sm.pdfSlides`, `sm.undoStack`, `sm.redoStack`, `sm.history`, `sm.selectedObject`, `sm.backgroundPdfData`, `sm.sm.objects`, `sm.sm.selectedObject`, `window.pages`, `window.currentPageIndex`, ومفاتيح `localStorage` المخصصة، إضافة إلى `state.dirty === false`, `state.saving === false`, `pendingSaves`, والمؤقتات.
- أي حقل معرّف بنوع فاسد (مثل كائن بدلاً من مصفوفة في `sm.sm.objects` أو نص بدلاً من مصفوفة في `window.pages`) لا يُستبدل بصمت بل يُسجَّل كـ`*_INVALID_TYPE` ويُفشل التفريغ لحماية سلامة العزل.
- تُتتبّع جميع مؤقتات `setTimeout` (`activeRestoreTimeoutIds`) ومؤقت `restoreRetryTimer` وتُلغى كلها في `clearRestoreTimers()` عند التفريغ أو عند بدء جلسة تحميل جديدة، مع حارس `loadEpoch` وجلسة `activeLoadSession` و`requestId` لمنع أي مؤقت قديم أو `Promise` متأخر من الكتابة فوق لوحة أحدث.

## 6. اختبارات الانحدار والتكامل مع CI

- **اختبارات JavaScript (Node 24)**:
  `node --check app/src/main/assets/board/src/tanboard-bridge-adapter.js && node app/src/test/js/tanboard-bridge-adapter.test.cjs`
  وتشمل: فشل `loadProjectState` متزامناً وبـ`Promise.resolve(false)` و`Promise.reject` والتحميل الجزئي والتراجع وقفل الحفظ، التحقق الصارم وفك غلاف التخزين، تكافؤ الأعداد الصحيحة وحدودها، سباق مؤقتات إعادة المحاولة والتنظيف عند التفريغ، فساد الأنواع ورفض تغيّر `state.boardId` عند الفشل. وتُنفَّذ تلقائياً داخل `.github/workflows/build-android.yml`.
- **اختبارات Android JVM**:
  `./gradlew :app:testDebugUnitTest --console=plain` (وبالأخص `TanBoardGatewayAndAckSaveTest.kt`).
