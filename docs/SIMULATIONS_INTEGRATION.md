# Interactive simulations integration

## Delivery

- Source repository: majd7772233-a11y/Tanweer-Simulations (private).
- Source Release: v1.0.0, archive Tanweer-Simulations-v1.0.0.zip.
- Archive size: 164,233,936 bytes.
- Archive SHA-256: 3518ef42dedc5d75b75ae828d1052ea575284918c862a9b13135452f363666e8.
- Static host: https://tanweer-simulations.magd.workers.dev.
- Worker: tanweer-simulations, independent of the Tanweer API Worker.
- Deployed Worker version: 9e0848c2-f37e-4e69-8745-e5f1154f7b08.
- Catalog: /catalog.json, schema version 1, 129 simulations.
- Immutable simulation URLs are versioned under /simulations/v1.0.0/<category>/<slug>/.
- 389 static assets were uploaded. The _headers file configures a five-minute catalog cache and one-year immutable cache for versioned simulation assets.

GitHub source and its Release are private. Cloudflare workers.dev static assets are public to anyone with the URL; the private GitHub setting does not make the deployed assets private. Do not put secrets or user data in this collection.

## Android behavior

`SIMULATIONS_BASE_URL` is a single BuildConfig value in `defaultConfig`, separate from the fixed `API_BASE_URL`. The app no longer has Production/Staging product flavors. The simulations URL remains `https://tanweer-simulations.magd.workers.dev/` for every Debug and Release build.

SimulationRepository:
- Fetches and validates the version-1 catalog, then keeps a local catalog copy for offline listing.
- Allows only catalog and /simulations/... paths; rejects traversal, encoded paths and unexpected hosts/URLs.
- Downloads one HTML simulation only when requested.
- Enforces the catalog's expected byte length and SHA-256 before promoting a .part file.
- Stores verified HTML under filesDir/simulations/<category>/<slug>/.
- Removes the saved HTML and checksum only when the user requests deletion.

SimulationsScreen:
- Is linked from the Academic section in the More/Extra Sections hub.
- Supports Arabic/English labels, search and category filtering.
- Opens an available remote simulation online or a verified saved HTML copy offline.
- Shows the saved state and provides explicit save/delete actions.
- Uses a WebView with JavaScript and DOM storage for the self-contained PhET HTML.

The catalog and HTML collection are not bundled into the APK. No D1 schema, API Worker route, R2 bucket, or backend database change is part of this integration.

## Verification

- Cloudflare deployed 389 static files successfully; the catalog, HTML and thumbnail returned HTTP 200.
- The live catalog contains 129 entries and Arabic metadata is valid UTF-8 without a BOM.
- The release builder was smoke-tested against a real simulation folder: metadata SHA-256 validation, versioned URLs, BOM-free catalog generation, _headers, and ZIP generation passed.
- :app:compileStagingDebugKotlin passed.
- SimulationAssetPathPolicyTest passed via the Staging Debug unit-test task.
- Staging Debug APK assembly passed. The full local unit suite ran 334 tests: 332 passed, 2 failed, 0 skipped. SimulationAssetPathPolicyTest passed. The two failures are existing unrelated locale-spacing and Windows/Robolectric AtomicFile assertions described in SESSION_HANDOFF.md.
- Physical-device checks remain required for remote WebView startup, offline save/open/delete, process restart, low storage, and TalkBack.

## Attribution follow-up

The source HTML collection is currently the owner's temporary test copy. The PhET logo/credit suppression has not been restored in this deployment. The owner explicitly plans to restore the logo and add the attribution inside the app after the current test cycle. Treat this release as a private-project test deployment and do not present it as a rights-cleared public distribution until that follow-up is complete.

## Academic subject mapping ? verification checkpoint (2026-12-01)

The current SimulationInfo catalogue model does not carry an authoritative subjectId, gradeId, or topicId. Its category/slug/title metadata is not a safe substitute for the school's actual subject registry. The subject Knowledge Base must therefore not infer or synthesize a Physics/Chemistry/Biology/Mathematics association from category names.

The existing simulations remain discoverable in the standalone simulations catalogue. A future integration should add an explicit, validated relation to the existing Tanweer subject/topic identifiers (and grade scope where applicable), then test that every linked simulation resolves to a current school subject. Until that contract exists, no per-subject simulation list should be shown.

The same 2026-12-01 source review confirmed that the exam DTO and API do not expose an exam media/attachments collection. Do not render fake exam attachments; extend the exam schema, service response, and authorization/download contract before adding an attachment UI.


## Unified application configuration (2026-12-06)

- The Android app now has one application ID (`com.magd.tanweer`) and one API origin (`https://tanweer.magd.workers.dev/`).
- The simulations Worker stays independent and retains `https://tanweer-simulations.magd.workers.dev/`.
- Environment product flavors have been removed; the independent simulation repository, catalog, offline files and URL policy are unchanged.
