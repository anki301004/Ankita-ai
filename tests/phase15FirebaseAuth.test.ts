import { test } from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import type express from "express";
import {
  createFirebaseAuthMiddleware,
  getAuthenticatedUser,
  resolveFirebaseSecurityConfig,
  type FirebaseAdminVerifier,
} from "../src/server/firebaseAuth.ts";
import {
  createAppAuthMiddleware,
  extractWebSocketSessionToken,
  issueAppSessionToken,
  resolveAppAuthConfig,
  verifyAppSessionToken,
} from "../src/server/appAuth.ts";
import {
  getMissingFirebaseWebEnvKeys,
  isFirebaseWebConfigured,
  mapFirebaseAuthError,
  readFirebaseWebConfig,
} from "../src/lib/firebaseClient.ts";
import { redactSecrets } from "../src/server/apiManager.ts";

// Note: All Firebase Admin checks in this file use a deterministic mock verifier
// for isolated unit testing. They do NOT replace live Firebase cloud verification.

const VALID_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJzdHVkZW50XzAxIn0.c2lnX3ZhbGlk";
const EXPIRED_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJleHBpcmVkIn0.c2lnX2V4cA";
const WRONG_PROJECT_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJ3cm9uZ19wcm9qIn0.c2lnX3dyb25n";
const INVALID_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJpbnZhbGlkIn0.c2lnX2JhZA";

function makeRes() {
  let statusCode = 200;
  let body: unknown = undefined;
  return {
    get statusCode() {
      return statusCode;
    },
    get body() {
      return body;
    },
    setHeader() {},
    status(code: number) {
      statusCode = code;
      return this;
    },
    json(payload: unknown) {
      body = payload;
      return this;
    },
  };
}

function makeMockVerifier(configured = true): FirebaseAdminVerifier {
  return {
    configured,
    async verifyIdToken(token: string) {
      if (!configured) return { valid: false, reason: "not_configured" };
      if (token === VALID_JWT) {
        return {
          valid: true,
          user: {
            uid: "uid-phase15-verified",
            email: "student@example.com",
            emailVerified: true,
            signInProvider: "password",
            projectId: "ankita-real-proj",
          },
        };
      }
      if (token === EXPIRED_JWT) return { valid: false, reason: "expired" };
      if (token === WRONG_PROJECT_JWT) return { valid: false, reason: "wrong_project" };
      return { valid: false, reason: "invalid_token" };
    },
    async verifyAppCheckToken(token: string) {
      if (!configured) return { valid: false, reason: "not_configured" };
      if (token === VALID_JWT) return { valid: true, appId: "1:111:android:222" };
      return { valid: false, reason: "invalid_app_check" };
    },
  };
}

async function execMw(mw: express.RequestHandler, headers: Record<string, string> = {}) {
  let nextCalled = false;
  const req = { method: "POST", headers } as unknown as express.Request;
  const res = makeRes();
  await mw(req, res as unknown as express.Response, () => {
    nextCalled = true;
  });
  return { req, nextCalled, statusCode: res.statusCode, body: res.body };
}

test("Cloud Run ADC (K_SERVICE / FIREBASE_USE_ADC) is recognized with FIREBASE_PROJECT_ID", () => {
  const unset = resolveFirebaseSecurityConfig({});
  assert.equal(unset.isConfigured, false);
  assert.equal(unset.adcConfigured, false);

  const cloudRun = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-real-proj",
    K_SERVICE: "ankita-backend",
  });
  assert.equal(cloudRun.isConfigured, true);
  assert.equal(cloudRun.adcConfigured, true);

  const explicitAdc = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-real-proj",
    FIREBASE_USE_ADC: "true",
  });
  assert.equal(explicitAdc.isConfigured, true);
  assert.equal(explicitAdc.adcConfigured, true);
});

test("Firebase ID token verification covers valid, invalid, expired, wrong-project, and missing auth", async () => {
  const cfg = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-real-proj",
    FIREBASE_AUTH_REQUIRED: "true",
  });
  const mw = createFirebaseAuthMiddleware({
    config: cfg,
    verifier: makeMockVerifier(true),
    requireAuth: true,
    requireAppCheck: false,
  });

  const ok = await execMw(mw, { authorization: `Bearer ${VALID_JWT}` });
  assert.equal(ok.nextCalled, true);
  assert.equal(getAuthenticatedUser(ok.req)?.uid, "uid-phase15-verified");

  const invalid = await execMw(mw, { authorization: `Bearer ${INVALID_JWT}` });
  assert.equal(invalid.nextCalled, false);
  assert.equal(invalid.statusCode, 401);

  const expired = await execMw(mw, { authorization: `Bearer ${EXPIRED_JWT}` });
  assert.equal(expired.nextCalled, false);
  assert.equal(expired.statusCode, 401);

  const wrongProj = await execMw(mw, { authorization: `Bearer ${WRONG_PROJECT_JWT}` });
  assert.equal(wrongProj.nextCalled, false);
  assert.equal(wrongProj.statusCode, 403);

  const missing = await execMw(mw, {});
  assert.equal(missing.nextCalled, false);
  assert.equal(missing.statusCode, 401);
});

test("Session issuance blocks anonymous calls when Firebase is configured and succeeds with verified UID", async () => {
  const configuredCfg = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-real-proj",
    FIREBASE_USE_ADC: "true",
    FIREBASE_AUTH_REQUIRED: "false",
  });
  const appCfg = resolveAppAuthConfig({
    APP_AUTH_MODE: "optional",
    ANKITA_SESSION_SECRET: "phase15-strong-signing-secret-0123456789",
    APP_SESSION_TTL_MS: "60000",
  });

  // Mirrors server.ts: once Firebase is configured, /api/auth/session requires verified identity
  const sessionMw = createFirebaseAuthMiddleware({
    config: configuredCfg,
    verifier: makeMockVerifier(true),
    requireAuth:
      configuredCfg.isConfigured || configuredCfg.authRequired || appCfg.mode === "required",
    allowAppSessionToken: false,
  });

  // Anonymous request must be rejected with 401
  const anon = await execMw(sessionMw, {});
  assert.equal(anon.nextCalled, false);
  assert.equal(anon.statusCode, 401);

  // App session token (2-segment) must NOT mint a new session without Firebase ID token
  const t0 = Date.now();
  const prevSession = issueAppSessionToken(appCfg, t0, "anon");
  const reuseAttempt = await execMw(sessionMw, { authorization: `Bearer ${prevSession.token}` });
  assert.equal(reuseAttempt.nextCalled, false);
  assert.equal(reuseAttempt.statusCode, 401);

  // Verified Firebase ID token succeeds and binds hashed UID
  const verified = await execMw(sessionMw, { authorization: `Bearer ${VALID_JWT}` });
  assert.equal(verified.nextCalled, true);
  const user = getAuthenticatedUser(verified.req);
  assert.ok(user);
  const hint = `fb_${crypto.createHash("sha256").update(user.uid).digest("hex").slice(0, 8)}`;
  const issued = issueAppSessionToken(appCfg, t0, hint);
  assert.ok(issued.sessionId.startsWith(`ses_${hint}_`));
  assert.equal(verifyAppSessionToken(issued.token, appCfg, t0 + 1000).valid, true);
  assert.equal(verifyAppSessionToken(issued.token, appCfg, t0 + 61_000).reason, "expired");

  // WebSocket subprotocol transport extracts verified session token cleanly
  const wsExtracted = extractWebSocketSessionToken({
    headers: { "sec-websocket-protocol": `ankita-auth.${issued.token}` },
    url: "/api/live",
  });
  assert.equal(wsExtracted, issued.token);
});

test("App Check enforcement rejects missing/invalid tokens and allows optional mode cleanly", async () => {
  const enforcedCfg = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-real-proj",
    FIREBASE_APP_CHECK_ENFORCE: "true",
  });
  const enforcedMw = createFirebaseAuthMiddleware({
    config: enforcedCfg,
    verifier: makeMockVerifier(true),
    requireAuth: false,
    requireAppCheck: true,
  });

  const missingAc = await execMw(enforcedMw, {});
  assert.equal(missingAc.nextCalled, false);
  assert.equal(missingAc.statusCode, 401);

  const invalidAc = await execMw(enforcedMw, { "x-firebase-appcheck": INVALID_JWT });
  assert.equal(invalidAc.nextCalled, false);
  assert.equal(invalidAc.statusCode, 401);

  const validAc = await execMw(enforcedMw, { "x-firebase-appcheck": VALID_JWT });
  assert.equal(validAc.nextCalled, true);

  // Optional mode compatibility when Firebase is unconfigured
  const optionalCfg = resolveFirebaseSecurityConfig({});
  const optionalMw = createFirebaseAuthMiddleware({
    config: optionalCfg,
    verifier: makeMockVerifier(false),
    requireAuth: false,
    requireAppCheck: false,
  });
  const anonAllowed = await execMw(optionalMw, {});
  assert.equal(anonAllowed.nextCalled, true);

  // AppAuth optional mode also permits anonymous request
  const appOptMw = createAppAuthMiddleware(resolveAppAuthConfig({ APP_AUTH_MODE: "optional" }));
  const appOptAllowed = await execMw(appOptMw, {});
  assert.equal(appOptAllowed.nextCalled, true);
});

test("Firebase Web config helper, error mapping, Android opt-in Gradle hook, and redaction remain safe", () => {
  assert.equal(isFirebaseWebConfigured({}), false);
  assert.deepEqual(getMissingFirebaseWebEnvKeys({}), [
    "VITE_FIREBASE_API_KEY",
    "VITE_FIREBASE_PROJECT_ID",
    "VITE_FIREBASE_APP_ID",
  ]);
  const cfg = readFirebaseWebConfig({
    VITE_FIREBASE_API_KEY: "pub-test-key",
    VITE_FIREBASE_PROJECT_ID: "demo-proj",
    VITE_FIREBASE_APP_ID: "1:1:web:abc",
  });
  assert.equal(cfg?.authDomain, "demo-proj.firebaseapp.com");

  assert.match(mapFirebaseAuthError({ code: "auth/operation-not-allowed" }), /Firebase Console/i);
  assert.match(mapFirebaseAuthError({ code: "auth/user-token-expired" }), /expired/i);
  assert.ok(!mapFirebaseAuthError({ code: "auth/internal-error", message: VALID_JWT }).includes(VALID_JWT));

  // Verify no fake google-services.json was created and opt-in Gradle hook separates release vs debug
  assert.equal(fs.existsSync("student-ai-android/android/app/google-services.json"), false);
  const gradleHook = fs.readFileSync("student-ai-android/android-overlay/firebase-appcheck.gradle", "utf8");
  assert.match(gradleHook, /googleServicesFile\.exists\(\)/);
  assert.match(gradleHook, /releaseImplementation "com\.google\.firebase:firebase-appcheck-playintegrity"/);
  assert.match(gradleHook, /debugImplementation "com\.google\.firebase:firebase-appcheck-debug"/);

  // Ensure auth headers and tokens are redacted from logs
  const scrubbed = redactSecrets(`Authorization: Bearer ${VALID_JWT}`);
  assert.ok(!scrubbed.includes(VALID_JWT));
});
