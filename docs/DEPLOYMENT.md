# ANKITA Student AI Assistant — Deployment & CI Guide

Unified application package ID: `com.ankita.studentaiassistant`

> **CRITICAL AUTHENTICATION WARNING:**
> Keep `APP_AUTH_MODE=optional` (and `FIREBASE_AUTH_REQUIRED=false`, `FIREBASE_APP_CHECK_ENFORCE=false`) until real Firebase Authentication and Play Integrity App Check are configured and verified end-to-end on both the web app and the Android APK. Enabling required enforcement early will lock out users.

---

## 1. Bun Toolchain & Lockfile Strategy

- The root repository uses **Bun `1.4.5`** with `bun.lock` as the single source of truth for dependencies (`Dockerfile` and `.github/workflows/build-student-ai-apk.yml` are both pinned to `1.4.5`).
- Always install root dependencies with:
  ```bash
  bun install --frozen-lockfile
  ```
- Do **not** commit a competing root `package-lock.json`.
- The production runtime executes on **Node.js `>=22.18.0`** (`node server.ts` using native TypeScript type-stripping).
- `student-ai-android/` is a standalone Capacitor `7.6.11` wrapper with its own `package.json` and currently no lockfile; the APK workflow intentionally keeps `npm install --no-audit --no-fund` inside `student-ai-android/` only.

---

## 2. GitHub Repository Variables & Secrets

### Repository Variables (non-secret public config)
| Variable | Purpose | Required |
| --- | --- | --- |
| `VITE_API_BASE_URL` | Public HTTPS Cloud Run backend URL embedded into the APK build (`https://<service>.run.app`). Must not contain credentials, query strings, or fragments. | Yes for `production` APK builds |

### Never put in `VITE_*` or GitHub APK workflow logs
- Do **not** place `GEMINI_API_KEY`, provider API keys, `ANKITA_SESSION_SECRET`, `ANKITA_ADMIN_PASSCODE`, `ANKITA_SECRETS_KEY`, `FIREBASE_SERVICE_ACCOUNT_JSON`, or `REDIS_URL` in `VITE_*` variables or Android assets.
- All provider keys and backend credentials remain strictly server-side in Cloud Run environment variables / Secret Manager.

### Firebase Client Web Config (when Firebase Auth is connected later)
- `VITE_FIREBASE_API_KEY`, `VITE_FIREBASE_PROJECT_ID`, and `VITE_FIREBASE_APP_ID` are public client identifiers (not server secrets), required only after a real Firebase project is registered.

---

## 3. APK Build Workflow (`.github/workflows/build-student-ai-apk.yml`)

- Triggered manually via `workflow_dispatch` with:
  - `build_mode`: `production` (requires HTTPS `VITE_API_BASE_URL`) or `local-dev` (allows empty or HTTP URL).
  - `api_base_url`: optional override for repository variable `VITE_API_BASE_URL`.
- Toolchain: **Bun `1.4.5`** (`bun install --frozen-lockfile` + `bun run build`) for the root React/Vite build, **Node.js 22**, **JDK 21 (Temurin)**, **Android SDK API 35 / Build-Tools 35.0.0**, and **Capacitor `7.6.11`**.
- Includes a safety check rejecting `.env*` or `.ankita-secrets` files inside `dist/` before Capacitor sync.
- Uploads the verified debug APK, SHA-256 checksum, and metadata artifacts.

---

## 4. Docker Build Verification Workflow (`.github/workflows/verify-docker.yml`)

- Runs automatically on pull requests touching Docker/build/server files and on manual `workflow_dispatch`.
- Uses **BuildKit** (`docker/setup-buildx-action@v3` + `docker/build-push-action@v6`) with `push: false` and `load: true`.
- Verifies:
  1. Both `builder` and `prod-deps` stages in `Dockerfile` use `bun install --frozen-lockfile`.
  2. `.dockerignore` excludes `.ankita-secrets/`, `.env`, `.env.*`, `node_modules/`, `dist/`, `student-ai-android/`, `tests/`, and `.git/`.
  3. The runtime container runs as non-root `USER node` on Node 22 with all required files present and forbidden paths absent.
  4. Container startup serves `GET /api/health` (`ok: true`) with no real API secrets mounted.
- Never pushes images, never logs into a registry, and never deploys to Cloud Run.

### Local BuildKit verification (when Docker is installed)
```bash
DOCKER_BUILDKIT=1 docker build --target runner -t ankita-student-ai:local-verify .
docker run --rm -p 127.0.0.1:3000:3000 -e NODE_ENV=production -e PORT=3000 -e APP_AUTH_MODE=optional ankita-student-ai:local-verify
```

---

## 5. Post-Deployment Smoke-Test Script (`scripts/smoke-test.ts`)

Run after deploying a backend instance to Cloud Run (or against a local server). The script is strictly read-only/non-destructive: it never sends user chat messages, never modifies provider state, and never prints tokens or secrets.

### Basic usage (unauthenticated + malformed-token checks)
```bash
node scripts/smoke-test.ts --url https://your-cloud-run-service.run.app
```
Or via environment variable:
```bash
SMOKE_TEST_URL=https://your-cloud-run-service.run.app node scripts/smoke-test.ts
```

### Optional authenticated checks (credentials via environment variables only)
```bash
SMOKE_TEST_SESSION_TOKEN="<session-token>" \
SMOKE_TEST_EXPECT_AUTH_REQUIRED=false \
node scripts/smoke-test.ts --url https://your-cloud-run-service.run.app
```

| Environment Variable | Purpose |
| --- | --- |
| `SMOKE_TEST_URL` / `BACKEND_URL` | Backend base URL (`https://` or `http://`, no embedded credentials or query strings). |
| `SMOKE_TEST_ID_TOKEN` | Optional Firebase ID token for authenticated HTTP/WebSocket checks. |
| `SMOKE_TEST_SESSION_TOKEN` | Optional backend HMAC session token (takes precedence if both are set). |
| `SMOKE_TEST_APP_CHECK_TOKEN` | Optional `X-Firebase-AppCheck` token header. |
| `SMOKE_TEST_EXPECT_AUTH_REQUIRED` | Set to `true` only after `APP_AUTH_MODE=required` or `FIREBASE_AUTH_REQUIRED=true` is enabled. |
| `SMOKE_TEST_TIMEOUT_MS` | Per-check timeout in milliseconds (`1000`–`60000`, default `10000`). |
| `SMOKE_TEST_ORIGIN` | Optional `Origin` header for CORS/WebSocket checks. |

### Checks & result statuses
- **PASS:** Check succeeded as expected.
- **FAIL:** Endpoint returned an unexpected status, timed out, redirected (e.g., cookie wall), accepted a malformed token, or leaked a secret pattern. Exit code is `1`.
- **SKIP:** Check could not run because optional credentials were not provided in environment variables (never counted as a false pass or fail). Exit code is `0` when zero checks fail.

Checks executed:
1. `GET /api/health` (`HTTP 200`, JSON `ok: true`, no redirect, no secret patterns).
2. `GET /api/providers/status` (`HTTP 200`, valid JSON, secret-leak scan).
3. `GET /api/voices` unauthenticated behavior (respects `SMOKE_TEST_EXPECT_AUTH_REQUIRED`).
4. `GET /api/voices` malformed Bearer token rejection (`401`/`403`/`503`).
5. `GET /api/voices` authenticated check (`SKIP` if no token env var is set).
6. `WS /api/live` malformed subprotocol token rejection (`Sec-WebSocket-Protocol`, never query string).
7. `WS /api/live` unauthenticated handshake check (closes immediately with `1000` if opened).
8. `WS /api/live` authenticated handshake check (`SKIP` if no token env var is set).

---

## 6. Cloud Run, Firebase & Redis Prerequisites

### Required Cloud Run runtime configuration (Secret Manager recommended)
- **AI Provider keys:** `GEMINI_API_KEY` (and any configured failover provider keys).
- **Security secrets (generate strong random values >= 32 chars):**
  - `ANKITA_SESSION_SECRET`
  - `ANKITA_ADMIN_PASSCODE`
  - `ANKITA_SECRETS_KEY`
- **Proxy & rate-limit settings:**
  - `TRUST_PROXY=true`
  - `RATE_LIMIT_TRUST_PROXY_HOPS=1`
  - Configure `RATE_LIMIT_*` overrides as documented in `.env.example`.
- **Cloud Run service requirements:**
  - Port `3000` (or injected `PORT`), HTTPS public URL, session affinity/timeout configured appropriately for `/api/live` WebSockets.
  - Do not rely on browser cookie walls (`__cookie_check.html`) for Capacitor Android APK traffic.
  - Ensure CORS allows the Capacitor Android origin (`https://localhost`) and header `X-Firebase-AppCheck`.

### Firebase Auth & Play Integrity App Check prerequisites (external setup required)

#### Public vs Private Configuration Matrix
| Variable | Scope | Expected Format / Notes |
| --- | --- | --- |
| `VITE_FIREBASE_API_KEY` | **Public** (Web bundle) | Firebase Web API key from Console (safe for client; restrict by HTTP referrer). |
| `VITE_FIREBASE_AUTH_DOMAIN` | **Public** (Web bundle) | `<project-id>.firebaseapp.com` (defaults automatically if omitted). |
| `VITE_FIREBASE_PROJECT_ID` | **Public** (Web bundle) | Firebase project ID string. |
| `VITE_FIREBASE_STORAGE_BUCKET` | **Public** (Web bundle, optional) | `<project-id>.firebasestorage.app` or `<project-id>.appspot.com`. |
| `VITE_FIREBASE_MESSAGING_SENDER_ID` | **Public** (Web bundle, optional) | Numeric sender ID string. |
| `VITE_FIREBASE_APP_ID` | **Public** (Web bundle) | `1:<num>:web:<hex>` Web app identifier. |
| `VITE_FIREBASE_RECAPTCHA_SITE_KEY` | **Public** (Web bundle, optional) | reCAPTCHA v3 site key for Web App Check. |
| `FIREBASE_PROJECT_ID` | **Server-side config** | Must match the Firebase Web/Android project ID. |
| `FIREBASE_EXPECTED_APP_ID` | **Server-side config** (optional) | If set, restricts accepted App Check tokens to this Firebase App ID. |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | **PRIVATE SECRET** (Secret Manager) | Single-line service account JSON; **never** put in `VITE_*`, git, or APK. |
| `GOOGLE_APPLICATION_CREDENTIALS` | **PRIVATE SECRET** (local dev only) | Filesystem path to downloaded service account JSON (never commit). |
| `FIREBASE_USE_ADC` | **Server-side config** | Set `true` on GCP/Cloud Run to use attached service account ADC (`K_SERVICE` also auto-enables ADC). |
| `FIREBASE_AUTH_REQUIRED` | **Server-side config** | Keep `false` until Web + Android sign-in are verified end-to-end. |
| `FIREBASE_APP_CHECK_ENFORCE` | **Server-side config** | Keep `false` until Play Integrity / reCAPTCHA App Check verification succeeds. |
| `FIREBASE_CHECK_REVOKED` | **Server-side config** | Optional (`false` default; `true` rejects revoked tokens with extra Auth lookup). |
| `ANKITA_SESSION_SECRET` | **PRIVATE SECRET** (Secret Manager) | Random HMAC-SHA256 signing secret (`>= 32` chars recommended). |

#### Local Development vs Cloud Run ADC
- **Local development:** Set `FIREBASE_PROJECT_ID` and point `GOOGLE_APPLICATION_CREDENTIALS` to a local service-account JSON stored outside the repo (or omit both to stay in unconfigured optional mode).
- **Cloud Run production:** Grant the Cloud Run runtime service account Firebase Authentication / App Check verification permissions, set `FIREBASE_PROJECT_ID` (and `FIREBASE_USE_ADC=true` explicitly alongside auto-detected `K_SERVICE`), and **do not** bake any JSON key file into the container image.

#### Firebase Console Setup Steps (Required before enabling enforcement)
1. **Enable Email/Password sign-in provider:** Firebase Console → **Authentication** → **Sign-in method** → enable **Email/Password** (and add your authorized Web/Cloud Run domains under **Settings → Authorized domains**).
2. **Copy Web app config:** Firebase Console → **Project settings** → **General** → **Your apps** → Web app → copy values into `VITE_FIREBASE_*` build env vars.
3. **Register Android app `com.ankita.studentaiassistant`:** Firebase Console → **Project settings** → **Add app → Android** → package name **`com.ankita.studentaiassistant`**.
4. **Add SHA-256 signing certificate fingerprints:**
   - Debug APK fingerprint (local testing): `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android`
   - Release APK / Play App Signing fingerprint (production): copy the SHA-256 from your release keystore or Google Play Console → **App integrity → App signing**.
   - Add **both** debug and release SHA-256 fingerprints in Firebase Console before downloading `google-services.json`.
5. **Download real `google-services.json`:** Place it at `student-ai-android/android/app/google-services.json` during CI/local build (never invent a fake file or commit credentials). The opt-in hook at `student-ai-android/android-overlay/firebase-appcheck.gradle` automatically activates only when that real file exists.
6. **Enable App Check with Play Integrity:** Firebase Console → **App Check** → register `com.ankita.studentaiassistant` with **Play Integrity** (release builds use `firebase-appcheck-playintegrity`; debug builds use `firebase-appcheck-debug` with registered debug tokens only — never ship debug providers in release builds).
7. **Rollout order:** Verify Web sign-in → Verify Android sign-in + Play Integrity token → Run `scripts/smoke-test.ts` with real test tokens → Only then switch `APP_AUTH_MODE=required`, `FIREBASE_AUTH_REQUIRED=true`, and (after monitoring) `FIREBASE_APP_CHECK_ENFORCE=true`.

#### Note on `/api/auth/session`
- While Firebase Admin is **not** configured and `APP_AUTH_MODE=optional`, `/api/auth/session` keeps optional backward compatibility.
- Once Firebase Admin **is** configured (`FIREBASE_PROJECT_ID` + credentials/ADC), `/api/auth/session` **refuses anonymous session issuance** and requires a verified Firebase ID token, binding the resulting short-lived HMAC session token to the SHA-256 hash of the verified Firebase UID.

### Redis shared rate-limiting prerequisites (for multi-instance Cloud Run)
- Provision a managed Redis-compatible instance reachable from Cloud Run (e.g., Memorystore via VPC connector or TLS `rediss://` endpoint).
- Set `REDIS_URL` via Secret Manager (and optionally `RATE_LIMIT_STORE=redis`).
- Until `REDIS_URL` is set, the backend automatically uses the bounded local per-instance memory limiter (limits are **not** globally shared across multiple Cloud Run instances).
