import { test } from "node:test";
import assert from "node:assert/strict";
import type express from "express";
import {
  createFirebaseAuthMiddleware,
  getAuthenticatedUser,
  isJwtFormat,
  resolveFirebaseSecurityConfig,
  type FirebaseAdminVerifier,
} from "../src/server/firebaseAuth.ts";
import {
  createAppAuthMiddleware,
  resolveAppAuthConfig,
} from "../src/server/appAuth.ts";
import {
  ATOMIC_RATE_LIMIT_LUA,
  SharedRateLimitClientManager,
  checkHybridRateLimit,
  createHybridHttpRateLimitMiddleware,
  resolveSharedRateLimitConfig,
  type RedisEvalClient,
} from "../src/server/sharedRateLimit.ts";
import { SlidingWindowRateLimiter } from "../src/server/rateLimit.ts";
import { evaluateProductionConfig } from "../src/server/productionConfig.ts";
import { ZeroCostApiManager, redactSecrets } from "../src/server/apiManager.ts";
import {
  WS_AUTH_PROTOCOL_PREFIX,
  clearClientAuthSession,
  ensureAppSessionToken,
  getWebSocketAuthProtocols,
  mergeClientAuthHeaders,
  registerClientIdentityProvider,
} from "../src/lib/authClient.ts";
import type { OriginPolicyConfig } from "../src/server/originSecurity.ts";

const VALID_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJ1c2VyMTIzIn0.c2lnbmF0dXJl";
const EXPIRED_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJleHBpcmVkIn0.c2lnbmF0dXJl";
const WRONG_PROJ_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJ3cm9uZ3Byb2oifQ.c2lnbmF0dXJl";
const INVALID_JWT =
  "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJpbnZhbGlkIn0.c2lnbmF0dXJl";

const CLOUD_RUN_POLICY: OriginPolicyConfig = {
  configuredAppOrigin: "https://ankita.example.run.app",
  pairedSharedOrigin: null,
  managedHostingProxy: true,
};

function createMockRes() {
  const headers = new Map<string, string>();
  let statusCode = 200;
  let body: unknown = undefined;
  return {
    headers,
    get statusCode() {
      return statusCode;
    },
    get body() {
      return body;
    },
    setHeader(name: string, value: string) {
      headers.set(name.toLowerCase(), value);
    },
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
            uid: "uid-real-verified-01",
            email: "student@example.com",
            emailVerified: true,
            signInProvider: "google.com",
            projectId: "ankita-prod",
          },
        };
      }
      if (token === EXPIRED_JWT) return { valid: false, reason: "expired" };
      if (token === WRONG_PROJ_JWT) return { valid: false, reason: "wrong_project" };
      return { valid: false, reason: "invalid_token" };
    },
    async verifyAppCheckToken(token: string) {
      if (!configured) return { valid: false, reason: "not_configured" };
      if (token === VALID_JWT) return { valid: true, appId: "1:123:android:abc" };
      return { valid: false, reason: "invalid_app_check" };
    },
  };
}

async function runMw(
  mw: express.RequestHandler,
  req: Partial<express.Request>
) {
  let nextCalled = false;
  const res = createMockRes();
  const fullReq = {
    method: "POST",
    headers: {},
    socket: { remoteAddress: "127.0.0.1" },
    ...req,
  } as unknown as express.Request;
  await mw(fullReq, res as unknown as express.Response, () => {
    nextCalled = true;
  });
  return { nextCalled, statusCode: res.statusCode, headers: res.headers, body: res.body, req: fullReq };
}

test("Firebase auth middleware verifies valid tokens, rejects invalid/expired/wrong-project/missing, and ignores spoofed headers", async () => {
  assert.equal(isJwtFormat(VALID_JWT), true);
  assert.equal(isJwtFormat("two.parts"), false);
  assert.equal(isJwtFormat("not-a-jwt"), false);

  const cfg = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-prod",
    FIREBASE_AUTH_REQUIRED: "true",
    FIREBASE_APP_CHECK_ENFORCE: "false",
  });
  const mw = createFirebaseAuthMiddleware({
    config: cfg,
    verifier: makeMockVerifier(true),
    requireAuth: true,
    allowAppSessionToken: false,
  });

  // Valid token succeeds and ignores client-supplied x-user-id/x-device-id
  const ok = await runMw(mw, {
    headers: {
      authorization: `Bearer ${VALID_JWT}`,
      "x-user-id": "spoofed-attacker-uid",
      "x-device-id": "spoofed-device",
    },
  });
  assert.equal(ok.nextCalled, true);
  assert.equal(getAuthenticatedUser(ok.req)?.uid, "uid-real-verified-01");
  assert.equal(getAuthenticatedUser(ok.req)?.appCheckVerified, false);

  // Invalid -> 401
  const bad = await runMw(mw, { headers: { authorization: `Bearer ${INVALID_JWT}` } });
  assert.equal(bad.nextCalled, false);
  assert.equal(bad.statusCode, 401);

  // Expired -> 401
  const exp = await runMw(mw, { headers: { authorization: `Bearer ${EXPIRED_JWT}` } });
  assert.equal(exp.nextCalled, false);
  assert.equal(exp.statusCode, 401);

  // Wrong project / audience -> 403
  const wp = await runMw(mw, { headers: { authorization: `Bearer ${WRONG_PROJ_JWT}` } });
  assert.equal(wp.nextCalled, false);
  assert.equal(wp.statusCode, 403);

  // Missing -> 401
  const missing = await runMw(mw, { headers: {} });
  assert.equal(missing.nextCalled, false);
  assert.equal(missing.statusCode, 401);

  // Unconfigured verifier when required -> 503 fail closed
  const unconfMw = createFirebaseAuthMiddleware({
    config: resolveFirebaseSecurityConfig({ FIREBASE_AUTH_REQUIRED: "true" }),
    verifier: makeMockVerifier(false),
    requireAuth: true,
  });
  const unconf = await runMw(unconfMw, { headers: { authorization: `Bearer ${VALID_JWT}` } });
  assert.equal(unconf.nextCalled, false);
  assert.equal(unconf.statusCode, 503);
});

test("Firebase App Check enforcement rejects missing/invalid tokens and accepts valid header attestations", async () => {
  const cfg = resolveFirebaseSecurityConfig({
    FIREBASE_PROJECT_ID: "ankita-prod",
    FIREBASE_AUTH_REQUIRED: "false",
    FIREBASE_APP_CHECK_ENFORCE: "true",
  });
  const mw = createFirebaseAuthMiddleware({
    config: cfg,
    verifier: makeMockVerifier(true),
    requireAppCheck: true,
    requireAuth: false,
  });

  // Missing X-Firebase-AppCheck -> 401
  const missing = await runMw(mw, { headers: {} });
  assert.equal(missing.nextCalled, false);
  assert.equal(missing.statusCode, 401);

  // Invalid X-Firebase-AppCheck -> 401
  const invalid = await runMw(mw, { headers: { "x-firebase-appcheck": INVALID_JWT } });
  assert.equal(invalid.nextCalled, false);
  assert.equal(invalid.statusCode, 401);

  // Valid App Check + Valid Firebase ID token -> allowed with appCheckVerified=true
  const valid = await runMw(mw, {
    headers: {
      "x-firebase-appcheck": VALID_JWT,
      authorization: `Bearer ${VALID_JWT}`,
    },
  });
  assert.equal(valid.nextCalled, true);
  assert.equal(getAuthenticatedUser(valid.req)?.appCheckVerified, true);

  // Optional mode still rejects malformed Authorization headers
  const optMw = createFirebaseAuthMiddleware({
    config: resolveFirebaseSecurityConfig({}),
    verifier: makeMockVerifier(false),
    requireAuth: false,
    requireAppCheck: false,
  });
  const malformed = await runMw(optMw, { headers: { authorization: "Bearer garbage" } });
  assert.equal(malformed.nextCalled, false);
  assert.equal(malformed.statusCode, 401);

  // appAuthMiddleware defers cleanly when Firebase already authenticated request
  const appAuth = createAppAuthMiddleware(
    resolveAppAuthConfig({ APP_AUTH_MODE: "required", ANKITA_SESSION_SECRET: "a".repeat(32) }),
    { isAlreadyAuthenticated: (r) => getAuthenticatedUser(r) !== null }
  );
  const deferred = await runMw(appAuth, valid.req);
  assert.equal(deferred.nextCalled, true);
});

test("client auth helper exchanges sessions only after identity, caches in memory, preserves admin auth, and avoids query-string WS tokens", async () => {
  clearClientAuthSession();
  registerClientIdentityProvider(null);

  // Without registered identity provider: no session call, no WS subprotocol
  let fetchCalls = 0;
  const mockFetch: typeof fetch = async (_url, init) => {
    fetchCalls += 1;
    const h = new Headers(init?.headers);
    assert.equal(h.get("Authorization"), `Bearer ${VALID_JWT}`);
    assert.equal(h.get("X-Firebase-AppCheck"), "ac-token-123");
    return new Response(
      JSON.stringify({ ok: true, token: "body.sig", expiresInSec: 3600 }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  };

  assert.equal(await ensureAppSessionToken("/api/auth/session", mockFetch), null);
  assert.equal(fetchCalls, 0);
  assert.deepEqual(getWebSocketAuthProtocols(), []);

  // Register provider -> obtains short-lived session token and exposes subprotocol header (no ?token=)
  registerClientIdentityProvider(async () => ({
    firebaseIdToken: VALID_JWT,
    appCheckToken: "ac-token-123",
  }));
  const tok1 = await ensureAppSessionToken("/api/auth/session", mockFetch);
  const tok2 = await ensureAppSessionToken("/api/auth/session", mockFetch);
  assert.equal(tok1, "body.sig");
  assert.equal(tok2, "body.sig");
  assert.equal(fetchCalls, 1);
  assert.deepEqual(getWebSocketAuthProtocols(), [`${WS_AUTH_PROTOCOL_PREFIX}body.sig`]);

  // Explicit admin Authorization header must NOT be overwritten
  const mergedAdmin = await mergeClientAuthHeaders(
    { Authorization: "Bearer admin-hex-token" },
    "/api/auth/session",
    mockFetch
  );
  assert.equal(mergedAdmin.get("Authorization"), "Bearer admin-hex-token");
  assert.equal(mergedAdmin.get("X-Firebase-AppCheck"), "ac-token-123");

  // Clean up module state
  registerClientIdentityProvider(null);
  assert.deepEqual(getWebSocketAuthProtocols(), []);
});

test("Redis shared rate limiter uses atomic Lua script, enforces 429, and falls back safely to bounded local limiter on failure", async () => {
  const counts = new Map<string, number>();
  let shouldFail = false;

  const fakeRedis: RedisEvalClient = {
    isReady: true,
    async connect() {
      this.isReady = true;
    },
    async eval(script, options) {
      assert.equal(script, ATOMIC_RATE_LIMIT_LUA);
      if (shouldFail) throw new Error("redis connection reset");
      const key = options.keys[0];
      const next = (counts.get(key) || 0) + 1;
      counts.set(key, next);
      return [next, 45_000];
    },
    async quit() {
      this.isReady = false;
    },
  };

  const sharedCfg = resolveSharedRateLimitConfig({
    RATE_LIMIT_STORE: "redis",
    RATE_LIMIT_REDIS_PREFIX: "ankita:test:",
  });
  const sharedMgr = new SharedRateLimitClientManager(sharedCfg, fakeRedis);
  const localLimiter = new SlidingWindowRateLimiter({ maxRequests: 2, windowMs: 60_000 });

  assert.equal(sharedMgr.getEffectiveBackend(), "redis");

  const opts = {
    scope: "chat",
    maxRequests: 2,
    windowMs: 60_000,
    localLimiter,
    sharedClient: sharedMgr,
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  };

  const r1 = await checkHybridRateLimit(opts, "198.51.100.5");
  assert.equal(r1.backend, "redis");
  assert.equal(r1.result.allowed, true);
  assert.equal(r1.result.remaining, 1);

  const r2 = await checkHybridRateLimit(opts, "198.51.100.5");
  assert.equal(r2.backend, "redis");
  assert.equal(r2.result.allowed, true);

  const r3 = await checkHybridRateLimit(opts, "198.51.100.5");
  assert.equal(r3.backend, "redis");
  assert.equal(r3.result.allowed, false);
  assert.ok(r3.result.retryAfterSec >= 1);

  // Middleware returns HTTP 429 + Retry-After cleanly
  const mw = createHybridHttpRateLimitMiddleware(opts);
  const mwBlocked = await runMw(mw, { headers: { "x-forwarded-for": "198.51.100.5" } });
  assert.equal(mwBlocked.nextCalled, false);
  assert.equal(mwBlocked.statusCode, 429);
  assert.ok(Number(mwBlocked.headers.get("retry-after")) >= 1);

  // Simulated Redis outage falls back cleanly to bounded local limiter (never crashes or allows unbounded growth)
  shouldFail = true;
  const fallbackRes = await checkHybridRateLimit(opts, "203.0.113.77");
  assert.equal(fallbackRes.backend, "memory_fallback");
  assert.equal(fallbackRes.result.allowed, true);
});

test("production config validator warns on missing/weak secrets without leaking secret values, and redaction covers Redis & Firebase JSON", () => {
  const secretVal = "short-secret-123456";
  const redisUrl = "rediss://default:SuperSecretRedisPass@redis.internal:6380/0";
  const saJson = '{"type":"service_account","private_key":"-----BEGIN PRIVATE KEY-----\\nABC123SECRET\\n-----END PRIVATE KEY-----"}';

  const report = evaluateProductionConfig({
    env: {
      NODE_ENV: "production",
      ANKITA_SESSION_SECRET: secretVal,
    },
    appAuth: resolveAppAuthConfig({ ANKITA_SESSION_SECRET: secretVal }),
    firebase: resolveFirebaseSecurityConfig({}),
    sharedRateLimit: resolveSharedRateLimitConfig({}),
  });

  assert.equal(report.isProduction, true);
  assert.equal(report.summary.sessionSecretConfigured, true);
  assert.equal(report.summary.sessionSecretStrong, false);
  assert.equal(report.summary.adminPasscodeConfigured, false);
  assert.equal(report.summary.redisConfigured, false);
  assert.ok(report.warnings.length >= 4);
  for (const w of report.warnings) {
    assert.ok(!w.includes(secretVal));
  }

  const mgr = new ZeroCostApiManager({
    env: {
      REDIS_URL: redisUrl,
      FIREBASE_SERVICE_ACCOUNT_JSON: saJson,
    },
  });
  const scrubbed = mgr.redactErrorText(new Error(`Boom ${redisUrl} ${saJson}`));
  assert.ok(!scrubbed.includes("SuperSecretRedisPass"));
  assert.ok(!scrubbed.includes("ABC123SECRET"));

  const scrubbedDirect = redactSecrets(`conn=${redisUrl}`);
  assert.ok(!scrubbedDirect.includes("SuperSecretRedisPass"));
  assert.ok(scrubbedDirect.includes("redis://[REDACTED_CREDENTIALS]"));
});
