# TanBoard Asset Licenses & Attribution Audit

This document records **only verifiable license files found directly in `app/src/main/assets/board/`** during inspection. Items without a bundled license file are explicitly marked as **Needs Verification** rather than assumed open-source.

## Verified Bundled Licenses

| Path | License File Present | Notes |
| --- | --- | --- |
| `assets/cmaps/` | `LICENSE` (2,080 bytes) | PDF.js CMap resources — keep LICENSE file intact. |
| `assets/standard_fonts/` | `LICENSE_FOXIT` (1,553 bytes), `LICENSE_LIBERATION` (4,414 bytes) | Foxit & Liberation fonts bundled with PDF.js — keep both LICENSE files intact. |
| `room/x-ray-me-svg-experiment/` | `LICENSE.txt` (1,123 bytes) | MIT-style experiment license file present on disk. |
| `mouse/curious-squid/` | `LICENSE.txt` (1,114 bytes) | Bundled license file present on disk. |
| `mouse/interactive-kitten/` | `LICENSE.txt` (1,126 bytes) | Bundled license file present on disk. |
| `mouse/mouse-touch-svg-light-trailing-cursor/` | `LICENSE.txt` (1,120 bytes) | Bundled license file present on disk. |
| `mouse/particle-emitter-mouse-trail/` | `LICENSE.txt` (1,111 bytes) | Bundled license file present on disk. |
| `mouse/segments-mouse-following/` | `LICENSE.txt` (1,114 bytes) | Bundled license file present on disk. |
| `mouse/dynamic-twinkling-particle-system-vanilla-js/` | `LICENSE.txt` (1,124 bytes) | Bundled license file present on disk. |
| `mouse/interactive-magic-wand-cursor-with-falling-star-effects/` | `LICENSE.txt` (1,131 bytes) | Bundled license file present on disk. |
| `mouse/mouse-trail/` | `LICENSE.txt` (1,170 bytes) | Bundled license file present on disk. |

## Bundled Third-Party Libraries & External Services (Verify Terms Before Commercial Redistribution)

| Asset / Service | Status | Notes |
| --- | --- | --- |
| `assets/pdf.min.js`, `assets/pdf.worker.min.js` | **Needs Verification** | PDF.js (typically Apache-2.0 upstream), verify exact header/version before store release. |
| `assets/peerjs.min.js` | **Needs Verification** | PeerJS bundle without standalone LICENSE file in folder. |
| `games/three.min.js` | **Needs Verification** | Three.js bundle without standalone LICENSE file in folder. |
| `games/baby-groot-interactive/` | **Needs Verification** | No standalone `LICENSE` file in directory; confirm author attribution/terms. |
| `games/malion/`, `games/إكس أو.html`, `games/مسدس البالون.html`, `games/quran_project.html` | **Needs Verification** | Confirm project owner rights and any embedded media/audio attribution. |
| `assets/Stickers/` (including `Gemini_Generated_Image_*.png`, `designarena_image_*.png`) | **Needs Verification** | Filenames suggest third-party/generated image origins; confirm distribution rights. |
| `room/Alphabet/out/` | **Needs Verification** | Pre-built Next.js export (`0cz1d0mv5g_q7.js` contains intentional UTF-8 decoder `\uFFFD` literals, not corrupted Arabic). |
| External Service: `https://spahboard-meeting.ninjascribe.workers.dev` | **External Official Dependency** | Intentional live sharing host operated externally; subject to that operator's availability, CSP, and terms. |
| External Repo: `https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/` | **Optional Resource Pack Origin** | Serves `manifest.json` and SHA-256-verified optional media packs. |
