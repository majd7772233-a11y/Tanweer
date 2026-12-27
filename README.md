# تنوير | Tanweer

**تنوير** منصة مدرسية تعاونية تنظّم الدروس والواجبات والاختبارات والفعاليات والجداول والأسئلة والكتب والمحادثات في مكان واحد، مع دعم المساهمة الطلابية والعمل دون اتصال.

> هذا المستودع هو مصدر الكود والوثائق النشطة. المرجع النهائي لأي حالة أو إعداد هو الفرع الرئيسي والكود الحالي، وليس سجلات التنفيذ القديمة.

## هوية التطبيق والخدمات

| المكوّن                 | القيمة المعتمدة                                                  |
| ----------------------- | ---------------------------------------------------------------- |
| اسم التطبيق بالعربية    | تنوير                                                            |
| اسم التطبيق بالإنجليزية | Tanweer                                                          |
| Android Application ID  | com.magd.tanweer                                                 |
| API Worker الرئيسي      | tanweer                                                          |
| API Base URL            | https://tanweer.magd.workers.dev/                                |
| قاعدة D1 المرجعية       | tanweer-staging-db — اسم داخلي تاريخي، وليست بيئة Staging منفصلة |
| خدمة المحاكاة المستقلة  | https://tanweer-simulations.magd.workers.dev/                    |

تطبيق Android واحد بتهيئتي Debug وRelease الاعتياديتين؛ لا توجد Product Flavors لبيئات Production/Staging. خدمة المحاكاة خدمة أصول ثابتة مستقلة عن API وD1.

## بنية المستودع

- app/ — تطبيق Android بـKotlin وJetpack Compose، وRoom للتخزين المحلي والمزامنة.
- server/ — Cloudflare Worker بـTypeScript، وقاعدة D1، وDurable Objects للاتصال اللحظي.
- docs/ — وثائق التشغيل النشطة وفهرس السجلات.
- docs/archive/ — تقارير وخطط وسجلات تاريخية؛ لا تُعامل كتعليمات تشغيل حية.
- Change Log/ — ملاحظات تغييرات الإصدارات.
- .github/workflows/ — فحوص البناء والاختبارات ومسارات العمليات اليدوية.

## المتطلبات

- Git.
- JDK 21 لبناء Android.
- Android SDK المناسب لـcompileSdk 36.
- Node.js 24 في CI؛ محلياً استخدم إصداراً يطابق شرط server/package.json (>=22.12.0).
- npm.

## بناء Android واختباره

من جذر المستودع على Windows:

    .\gradlew.bat --version
    .\gradlew.bat testDebugUnitTest
    .\gradlew.bat assembleDebug

الناتج الافتراضي:

    app/build/outputs/apk/debug/app-debug.apk

لبناء Release موقّع، يلزم توفير ملف التوقيع وإعداداته خارج Git عبر متغيرات البيئة التي يستهلكها Gradle: KEYSTORE_PATH وKEYSTORE_PASSWORD وKEY_ALIAS وKEY_PASSWORD. لا تضع مفاتيح التوقيع أو كلمات المرور في المستودع أو السجلات.

GitHub Actions يبني Debug ويختبره تلقائياً. إنشاء Release موقّع يتطلب تشغيل workflow_dispatch يدوياً، واختيار build_release=true، ومن فرع main فقط. لا يوجد نشر متجر تلقائي.

## تشغيل الخادم واختباره

    cd server
    npm ci
    npm run dev
    npm run types
    npm test -- --run

يمكن التحقق من تكوين Worker دون نشره:

    npx wrangler deploy --dry-run --env=''

لا تستخدم npm run db:migrate:prod أو npm run deploy كأوامر تطوير اعتيادية. نشر Worker الإنتاجي وتطبيق D1 migrations يمران عبر الإجراء اليدوي المخصص، وبعد مراجعة وموافقة صريحة. نجاح dry-run لا يعني حدوث نشر.

## مسارات التشغيل

- Android CI: اختبارات Unit Tests ثم بناء Debug والتحقق من APK ورفع artifact.
- Server CI: تدقيق اعتماديات، TypeScript، اختبارات، وWrangler dry-run. لا يطبق migrations ولا ينشر Worker.
- Production deploy: workflow_dispatch يدوي من main فقط، مع فحص مبكر للفرع والحدث. يتضمن الإجراء تطبيق migrations قبل نشر Worker؛ لذلك يتطلب مراجعة مجموعة migrations كاملة وموافقة تشغيلية مستقلة.
- Generate Books Catalog: مسار منفصل يعتمد على إصدارات GitHub ويكتب catalog.json إلى main عند الحاجة. راجع تعريفه قبل تشغيله.

## قواعد بيانات وخيارات الرجوع

tanweer-staging-db هي قاعدة D1 النشطة الوحيدة المرتبطة بالـWorker الرئيسي. تحتفظ Cloudflare بقاعدة tanweer-db القديمة كخيار رجوع مؤقت غير مربوط؛ لا تطبق عليها migrations ولا تحذفها قبل انتهاء التحقق وموافقة مستقلة. لا تفترض أن الاسم الداخلي الذي يتضمن كلمة staging يعني وجود بيئة API تجريبية نشطة.

## الوثائق

- [فهرس الوثائق النشطة والمؤرشفة](docs/README.md)
- [تعليمات المساعد البرمجي](GPT.md)
- [معمارية المشروع](PROJECT_ARCHITECTURE.md)
- [خارطة الطريق](ROADMAP.md)
- [دليل الخادم](server/README.md)
- [تكامل المحاكاة](docs/SIMULATIONS_INTEGRATION.md)
- [تكامل السبورة التفاعلية TanBoard](app/src/main/assets/board/RESOURCE-INTEGRATION.md) — تعتمد المشاركة الحية رسمياً ودون تعديل على `https://spahboard-meeting.ninjascribe.workers.dev` داخل `WebView` ثانوي معزول بدون جسر JS (مع السماح بـ `sapah-board-95e6d-default-rtdb.firebaseio.com` كمورد فرعي فقط هناك وإبقائه محجوباً محلياً)، واستقلالية لقطات السبورة المحلية عن غرفة Spahboard (`externalSyncsLocalSnapshot: false`)، وحفظ مؤكد بـ `UUID requestId` + `boardId`، مع ضغط محلي غير فاقد للبيانات للقطات التي تتجاوز `512 KiB` (حتى `4 MiB` خام / `1 MiB` مخزّن) بحالة `LOCAL_ONLY_OVERSIZED`، ومخزن محلي دائم لتسجيل الغرفة المعلّق، وتنزيل متسلسل عبر `WorkManager` مع تحقق `SHA-256` عند التقديم. (قاعدة البيانات المحلية Room v34، ومكتبة الكتب تعتمد `catalog.v2.json` بـ362 كتاباً و203 عائلات ضمن المنهج اليمني الموحّد. تدقيق التراخيص الكامل مؤجّل حالياً بقرار المالك.)

## السلامة والنشر

لا تنشر Worker أو تطبق D1 migrations أو تغيّر أسرار Cloudflare أو تحذف قواعد بيانات/Namespaces أو تثبّت APK أو تنشره على متجر ضمن عمل التوثيق المعتاد. هذه أعمال تشغيلية منفصلة تحتاج طلباً وموافقة صريحة. لا تعتبر CI بديلاً عن اختبار Android فعلي، ولا تدّعِ نجاح اختبار لم يُشغّل.
