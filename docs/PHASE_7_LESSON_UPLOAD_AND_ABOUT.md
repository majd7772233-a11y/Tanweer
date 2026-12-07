# Phase 7 — Lesson upload and About experience

## Scope

This phase implements the lesson-documentation and About/Privacy UX tranche from the remediation audit. It does not include physical-device acceptance, the staging workflow default-branch change, production deployment, or unrelated remediation items.

## 7.1 Lesson documentation wizard

- Replaced the single long form with four progressive steps: subject, lesson details, page studio, and review/publish.
- Kept the full-resolution camera capture path and Android system photo picker. Gallery selection supports batches and is capped at 20 pages per draft.
- Added page-level rotation, black-and-white processing, symmetric crop (0–28% per edge), retry after processing failure, ordering controls, and remove-with-undo.
- Image processing is serialized to bound peak bitmap memory. Full-resolution processed attachments remain the upload source; UI previews are decoded at up to 320 pixels on the longest edge.
- Draft metadata is stored atomically under app-private filesDir/lesson_upload_drafts, keyed by a SHA-256 digest of the authenticated account identifier. Image bytes remain in the existing private source and pending-upload directories.
- Draft records are versioned, limited to 20 pages and 256 KB, validate unique page IDs, and sanitize both source and processed file references on save and load. Only expected app-private files and filenames are accepted; a page without at least one valid private media reference makes the save fail instead of silently dropping that page.
- Draft reads use AtomicFile.openRead() before validating the recovered content, so the committed backup can be restored after an interrupted write. The 256 KB limit is checked before starting an atomic write.
- Draft restore preserves title, description, subject, date, wizard step, processing options, ordering, rotation, crop amount, and surviving image references. A missing processed output can be recreated from the private source copy.
- Automatic draft persistence waits until camera/gallery import and page processing settle; this prevents an in-progress external URI from replacing the last durable private-file references. Cancellation is rethrown rather than treated as a normal save failure.
- The wizard waits for camera/gallery import and processing to settle before saving and closing. Publishing hands processed files to the existing outbox and removes only private source copies; it does not delete media owned by pending synchronization.
- Publication includes the account ID captured by the wizard and rejects a publish when the active authenticated account has changed. Gallery-picker and camera-permission results are also scoped to the account that launched them.
- In-memory draft state is cleared when a different authenticated account is confirmed, while an initial SavedState restoration and an in-flight external camera result are handled by the existing restoration path.

## 7.2 About Tanweer and privacy

- Added dedicated About and Privacy destinations with origin-aware Back navigation.
- The About page presents the product introduction as an animated open/close book with two navigable content pages, current version/build information, and links to Privacy and the existing bug-report route.
- Developer name, support email, and support phone are optional build values. No personal contact details are committed or fabricated. Configure locally in local.properties using tanweer.about.developerName, tanweer.about.supportEmail, and tanweer.about.supportPhone, or provide CI environment variables TANWEER_ABOUT_DEVELOPER_NAME, TANWEER_ABOUT_SUPPORT_EMAIL, and TANWEER_ABOUT_SUPPORT_PHONE.
- Added Arabic and English privacy copy covering observed data categories, local Room storage, Cloudflare service processing, role-based access, device permissions, chats, retention limitations, user choices, and security scope. The copy explicitly does not claim end-to-end encryption or a fixed retention period that the current implementation does not establish.
- When no support address or phone is configured, the corresponding actions are omitted and the Privacy copy directs users to officially published school/operator channels.
- Increased the new wizard and About/Privacy typography so normal text does not fall below 12sp.

## 7.3 Rendering, performance, and fallback

- The decorative lesson-studio effect is an optional GLES 2.0 surface; the Compose Canvas remains the always-available visual fallback.
- Rendering is demand-driven at approximately 30 frames per second rather than running an unrestricted continuous render loop. The frame scheduler is stopped on pause/detach and resumed with the lifecycle.
- The OpenGL layer is disabled for low-RAM devices, battery-saver mode, severe-or-higher thermal status, reduced motion, or unavailable capability/settings information. Shader initialization failures are logged while preserving the Canvas fallback.
- Shader attribute lookup is cached and shader resources are released on both successful and failed linking paths.
- LessonStudioRenderingPolicyTest covers GLES capability, low-RAM, reduced-motion, power-saver, and severe-thermal fallback decisions.

## Automated verification — 5 December 2026

- Gradle task :app:compileStagingDebugKotlin — PASS.
- Gradle task :app:testStagingDebugUnitTest — PASS: 441 tests, 100 XML reports, 0 failures, 0 errors, 0 skipped.
- Gradle task :app:assembleStagingDebug — PASS.
- git diff --check — PASS.
- Staging Debug APK: app/build/outputs/apk/staging/debug/app-staging-debug.apk
- APK size: 36,452,661 bytes.
- APK SHA-256: 01CB75F6B10B693EFF6B0A4B2A4D1E3FE789F59064CA4B083810B501434684D3.

No emulator or physical device has been started as part of this phase. No install or manual visual sign-off is claimed. Camera/gallery behavior, TalkBack traversal, RTL visual acceptance, OLED/low-RAM GPU fallback, thermal behavior under sustained load, rendering stability, and real-device performance remain manual acceptance items.

## Not included

- No changes to main, Production, the Staging Worker, D1, or server APIs.
- No change to the default branch or GitHub Actions workflow triggers that require a main-branch edit.
- No real-device/emulator tests, installation, or manual visual sign-off.
- Exact-SHA remote CI has not yet been checked for this phase commit.

## Server dependency-security follow-up — 5 December 2026

The PR CI security baseline identified the vulnerable WebSocket dependency chain under the previously locked Wrangler version. Updated the server development dependency floor to Wrangler 4.171.0 and regenerated server/package-lock.json. The resulting resolved chain is Wrangler 4.171.0, Miniflare 5.20261201.0-beta, Workerd 1.20261201.1, and ws 8.23.1.

- npm ci — PASS.
- npm audit --audit-level=moderate — PASS, zero vulnerabilities.
- npm run types — PASS.
- Vitest — PASS: 64 files, 505 tests.
- Wrangler deploy --dry-run --env staging — PASS; confirms the Worker bundle and bindings only. No deployment was performed.

This is a package-manifest/lockfile maintenance change only. No Worker handlers, D1 schema, server API contract, or production resource was changed.