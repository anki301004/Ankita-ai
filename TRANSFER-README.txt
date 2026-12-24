ANKITA Student AI Assistant — Centralized API Base URL Transfer Package
======================================================================

Target repository: anki301004/Ankita-ai
Target branch:     feature/student-ai-standalone-apk
Package file:      ankita-api-base-url-transfer.zip
Source files:      13 (2 added, 11 modified)
Total ZIP entries: 14 (13 source/workflow files + TRANSFER-README.txt)

IMPORTANT NOTES
---------------
- This package was prepared strictly offline from /app/applet. Nothing has been
  committed, pushed, deployed, or built in GitHub Actions.
- Protected files were NOT modified or included:
    server.ts, android/, android-companion/,
    .github/workflows/build-apk.yml,
    .github/workflows/build-android-option-b.yml
- No .env files, API keys, tokens, credentials, node_modules, or dist/ outputs
  are included.
- Backend CORS limitation: server.ts currently has no Access-Control-Allow-Origin
  or OPTIONS preflight headers. Cross-origin requests from the Capacitor WebView
  (https://localhost) require CORS configured on the deployed HTTPS backend.
- No real deployed backend was tested yet.

INCLUDED FILES & SHA-256 CHECKSUMS
----------------------------------
[NEW] src/lib/api.ts
  Size:   3341 bytes
  SHA256: 72696e42fd8408726054835549d5694c79e31e8c423268ad78ed840381c72040
  Change: Centralized VITE_API_BASE_URL helper (normalizeApiBaseUrl, getApiBaseUrl, resolveApiUrl, apiFetch, resolveWebSocketUrl) with safe local-dev fallback and external/127.0.0.1:8765 passthrough.

[NEW] tests/api.test.ts
  Size:   2847 bytes
  SHA256: 4980ae2bf4758ccc117e88e5ccc65eca03e9b00fff898264b04e18ecb877b5c6
  Change: Unit tests covering URL normalization, trailing slashes, subpaths, local bridge/external passthrough, and WebSocket protocol mapping.

[MOD] src/lib/bridgeDispatch.ts
  Size:   12139 bytes
  SHA256: aff4714457fb6b7de53174e830d583e2c4ea2c16e60b7fcb272436fab02abf39
  Change: Migrated /api/bridge/status and /api/bridge/enqueue to apiFetch (via ./api.ts); left all http://127.0.0.1:8765 local bridge calls untouched.

[MOD] src/lib/companionDownload.ts
  Size:   12797 bytes
  SHA256: 9040a24d630208b3d8aed4304f31af10c4613c9fe38ee25e9d24e9871b0ebd95
  Change: Wrapped /api/companion/* endpoints with resolveApiUrl (via ./api.ts); preserved credentials: "include", exported constants, and archive validation.

[MOD] src/App.tsx
  Size:   189307 bytes
  SHA256: 693800a5e459f73667112f11ff5aafa319352f326f98da8f0daf96025e3f1ae1
  Change: Migrated /api/tts, /api/evolve/reflect, /api/research/deep, /api/free/define, /api/free/wiki, /api/free/weather, /api/chat, /api/flashcards/generate, and /api/timetable/extract to apiFetch; defaulted bridgePairUrl and onCopyBridgeUrl to getApiBaseUrl() || window.location.origin; left external fetch(val, { mode: "no-cors" }) untouched.

[MOD] src/components/ApiManagerView.tsx
  Size:   76103 bytes
  SHA256: 5e2a8d50f80f20928d06e5ec7cc0374f8299fe943af606e20c4e153b7096c168
  Change: Migrated all 15 /api/providers/* REST calls to apiFetch.

[MOD] src/components/ChatView.tsx
  Size:   76046 bytes
  SHA256: 87b91ed1e04498ba00dbc4a76c6974c1361e163944f632a3a16404aa62437fe7
  Change: Migrated /api/transcribe to apiFetch.

[MOD] src/components/FreeKitView.tsx
  Size:   25340 bytes
  SHA256: 954db1f7604fe774e1f838f6c1cf4e3c194616b9b09917e618ed6438e4c04626
  Change: Migrated /api/free/wiki, /api/free/define, and /api/free/weather to apiFetch.

[MOD] src/components/ImageGenerateModal.tsx
  Size:   27557 bytes
  SHA256: c6d0d791406d0fd92f06a32cec35b7340e4bd5c43c10834b5420dbb11ea04f15
  Change: Migrated /api/image/generate and /api/image/enhance to apiFetch; left fetch(currentImage.imageUrl) untouched.

[MOD] src/components/MasterReportView.tsx
  Size:   19918 bytes
  SHA256: e66de7bd4be449534f920ae52057e24642a6480f34524dffb5790ff92e42f2a6
  Change: Migrated /api/report/synthesize to apiFetch.

[MOD] src/components/VisionControlView.tsx
  Size:   22924 bytes
  SHA256: 27463ab7cbd698fa9597a4611c5a7fdb494a6ed752ef8e63eab6193a246e7646
  Change: Migrated /api/vision/analyze to apiFetch.

[MOD] src/components/VoiceAgentPanel.tsx
  Size:   72793 bytes
  SHA256: 628871ddc995f8d8b74928b9db485f24c1e8d72ffd29e547c424080a3f66e925
  Change: Migrated /api/voices to apiFetch and updated WebSocket creation to new WebSocket(resolveWebSocketUrl("/api/live")); preserved all voice init, audio, streaming, and interrupt handlers.

[MOD] .github/workflows/build-student-ai-apk.yml
  Size:   13918 bytes
  SHA256: dc5d666858299b7581f1432c9b3013582cb2400fff08be2646e9224443297a1d
  Change: Added workflow_dispatch inputs build_mode (production default / local-dev) and api_base_url (falling back to vars.VITE_API_BASE_URL), normalized/validated URL, passed VITE_API_BASE_URL only to npm run build (no secrets), verified embedding in dist/assets in production mode, and preserved Capacitor, icon, permission, signing, and artifact steps.

EXTRACTION & VERIFICATION IN TERMUX / LOCAL CHECKOUT
----------------------------------------------------
1. Confirm you are on branch feature/student-ai-standalone-apk:
     git branch --show-current
2. Verify archive integrity and SHA-256 before extracting.
3. Extract into repository root (preserving exact paths):
     unzip -o ankita-api-base-url-transfer.zip -x TRANSFER-README.txt
4. Verify per-file SHA-256 checksums above, then review:
     git status
     git diff
5. Verify tests and builds:
     npm run lint
     npm run build
     node --experimental-strip-types --test tests/api.test.ts tests/bridgeDispatch.test.ts tests/companionDownload.test.ts
6. Commit and push ONLY to feature/student-ai-standalone-apk after review.
