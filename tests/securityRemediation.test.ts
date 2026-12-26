import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "fs";
import os from "os";
import path from "path";
import type express from "express";
import { BridgeChannelStore, resolveBridgeStoreConfig } from "../src/server/bridgeStore.ts";
import { ZeroCostApiManager, redactSecrets } from "../src/server/apiManager.ts";
import {
  SlidingWindowRateLimiter,
  createHttpRateLimitMiddleware,
  resolveAiRateLimitConfig,
} from "../src/server/rateLimit.ts";
import {
  WS_AUTH_PROTOCOL_PREFIX,
  extractWebSocketSessionToken,
  issueAppSessionToken,
  resolveAppAuthConfig,
} from "../src/server/appAuth.ts";
import { safeSendWsJson } from "../src/server/wsSecurity.ts";
import type { OriginPolicyConfig } from "../src/server/originSecurity.ts";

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

test("BridgeChannelStore bounds memory, evicts LRU channels, expires TTL entries, and preserves legitimate flow", () => {
  const cfg = resolveBridgeStoreConfig({});
  assert.equal(cfg.maxChannels, 1000);
  assert.equal(cfg.channelTtlMs, 300_000);
  assert.equal(cfg.commandTtlMs, 30_000);

  const store = new BridgeChannelStore({
    maxChannels: 3,
    channelTtlMs: 10_000,
    commandTtlMs: 5_000,
    onlineWindowMs: 6_000,
  });

  // Read-only getStatus must never allocate channels for unknown pairCodes
  const missing = store.getStatus("ZZZZ", 1000);
  assert.equal(missing.online, false);
  assert.equal(missing.pending, 0);
  assert.equal(store.size, 0);

  // Legitimate enqueue, dedupe, poll, and ack
  const first = store.enqueue(
    "PAIR1",
    { id: "cmd-1", action: "tap", x: 0.5, y: 0.5, createdAt: 1000 },
    1000
  );
  assert.equal(first.duplicate, false);
  assert.equal(first.queued, 1);

  const dup = store.enqueue(
    "PAIR1",
    { id: "cmd-1", action: "tap", x: 0.5, y: 0.5, createdAt: 1200 },
    1200
  );
  assert.equal(dup.duplicate, true);
  assert.equal(dup.queued, 1);

  const polled = store.poll("PAIR1", 2000);
  assert.equal(polled?.id, "cmd-1");
  assert.equal(store.getStatus("PAIR1", 2500).online, true);

  store.ack(
    "PAIR1",
    { id: "cmd-1", status: "ok", message: "Tapped", at: 2600 },
    2600
  );
  assert.equal(store.getStatus("PAIR1", 2700).lastAck?.id, "cmd-1");

  // Command TTL expiry drops stale queued commands
  store.enqueue("PAIR1", { id: "cmd-old", action: "press_home", createdAt: 3000 }, 3000);
  assert.equal(store.getStatus("PAIR1", 9000).pending, 0);

  // Bounding + LRU eviction prevents random pairCode memory growth
  store.enqueue("PAIR2", { id: "c2", action: "press_back", createdAt: 9100 }, 9100);
  store.enqueue("PAIR3", { id: "c3", action: "press_back", createdAt: 9200 }, 9200);
  assert.equal(store.size, 3);

  // Touch PAIR1 so PAIR2 becomes oldest
  store.poll("PAIR1", 9300);
  store.enqueue("PAIR4", { id: "c4", action: "press_back", createdAt: 9400 }, 9400);
  assert.equal(store.size, 3);
  assert.equal(store.getStatus("PAIR2", 9500).lastSeenAt, 0);
  assert.equal(store.getStatus("PAIR1", 9500).online, true);

  // Periodic sweep clears all TTL-expired channels
  const evicted = store.sweep(25_000);
  assert.equal(evicted, 3);
  assert.equal(store.size, 0);
});

test("secret redaction strips ANKITA_SECRETS_KEY, ANKITA_GITHUB_TOKEN, GitHub tokens, auth headers, URLs, and error text", () => {
  const secretsKey = "MasterVaultKeyXYZ98765";
  const githubToken = "ghp_0123456789abcdefghijKLMNOPQRST";
  const githubPat = "github_pat_11ABCDEFG0123456789_abcdef123456";

  const mgr = new ZeroCostApiManager({
    env: {
      ANKITA_SECRETS_KEY: secretsKey,
      ANKITA_GITHUB_TOKEN: "custom-gh-token-value-777",
      ANKITA_ADMIN_PASSCODE: "AdminSecretPass88",
    },
  });

  const leakedErr = new Error(
    `Fetch failed Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretpayload | ` +
      `https://api.example.com/v1?access_token=UrlSecret99&ok=1 | ` +
      `${secretsKey} | custom-gh-token-value-777 | ${githubToken}`
  );
  const redacted = mgr.redactErrorText(leakedErr);
  assert.ok(!redacted.includes(secretsKey));
  assert.ok(!redacted.includes("custom-gh-token-value-777"));
  assert.ok(!redacted.includes("ghp_0123456789"));
  assert.ok(!redacted.includes("eyJhbGciOiJIUzI1NiJ9"));
  assert.ok(!redacted.includes("UrlSecret99"));

  const patRedacted = redactSecrets(`token=${githubPat} | ${githubPat}`);
  assert.ok(!patRedacted.includes("github_pat_11ABCDEFG"));
});

test("admin auth ignores legacy claimedAdminHash and invalidates sessions when ANKITA_ADMIN_PASSCODE is removed", () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "ankita-legacy-admin-"));
  try {
    // Seed a legacy vault.json containing a claimedAdminHash
    const legacyVault = {
      version: 1,
      updatedAt: new Date().toISOString(),
      policy: {
        FREE_ONLY: true,
        PAID_API_ENABLED: false,
        AUTO_BILLING: false,
        AUTO_CREDIT_PURCHASE: false,
        policyUpdatedAt: null,
        policyUpdatedReason: null,
      },
      claimedAdminHash: "deadbeef0123456789abcdef01234567:0123456789abcdef",
      providers: [],
    };
    fs.writeFileSync(path.join(tmpDir, "vault.json"), JSON.stringify(legacyVault), "utf8");

    const mgrNoEnv = new ZeroCostApiManager({ env: {}, vaultDir: tmpDir });
    assert.equal(mgrNoEnv.getAdminAuthState().mode, "setup_disabled");
    const loginBlocked = mgrNoEnv.loginAdmin("anything");
    assert.equal(loginBlocked.ok, false);
    assert.equal(loginBlocked.statusCode, 503);
    assert.equal(mgrNoEnv.claimAdminPassword("NewPass123!").statusCode, 503);

    // Policy unlock must also fail closed when env passcode is absent
    const policyAttempt = mgrNoEnv.updatePolicy({
      freeOnly: false,
      password: "anything",
      confirmDisableFreeOnly: true,
    });
    assert.equal(policyAttempt.ok, false);

    // Configured env passcode works normally; removing it immediately invalidates active sessions
    const envObj: Record<string, string | undefined> = { ANKITA_ADMIN_PASSCODE: "ActivePass!2026" };
    const mgrEnv = new ZeroCostApiManager({ env: envObj, vaultDir: tmpDir });
    assert.equal(mgrEnv.getAdminAuthState().mode, "env_configured");
    const loginOk = mgrEnv.loginAdmin("ActivePass!2026");
    assert.equal(loginOk.ok, true);
    assert.equal(mgrEnv.verifyAdminToken(`Bearer ${loginOk.token}`), true);

    // Simulate removing ANKITA_ADMIN_PASSCODE at runtime
    delete envObj.ANKITA_ADMIN_PASSCODE;
    assert.equal(mgrEnv.getAdminAuthState().mode, "setup_disabled");
    assert.equal(mgrEnv.verifyAdminToken(`Bearer ${loginOk.token}`), false);
    assert.equal(mgrEnv.loginAdmin("ActivePass!2026").statusCode, 503);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test("new provider status, admin state, logout, and isolated policy rate limits enforce 429 independently", () => {
  const cfg = resolveAiRateLimitConfig({});
  assert.equal(cfg.providerStatusMax, 30);
  assert.equal(cfg.adminStateMax, 30);
  assert.equal(cfg.adminLogoutMax, 20);
  assert.equal(cfg.adminPolicyMax, 10);

  const policyLimiter = new SlidingWindowRateLimiter({ maxRequests: 1, windowMs: 60_000 });
  const claimLimiter = new SlidingWindowRateLimiter({ maxRequests: 1, windowMs: 60_000 });
  const statusLimiter = new SlidingWindowRateLimiter({ maxRequests: 1, windowMs: 60_000 });
  const stateLimiter = new SlidingWindowRateLimiter({ maxRequests: 1, windowMs: 60_000 });
  const logoutLimiter = new SlidingWindowRateLimiter({ maxRequests: 1, windowMs: 60_000 });

  const makeReq = () =>
    ({
      method: "POST",
      headers: { "x-forwarded-for": "203.0.113.10" },
      socket: { remoteAddress: "127.0.0.1" },
    }) as unknown as express.Request;

  const invoke = (mw: express.RequestHandler) => {
    let nextCalled = false;
    const res = createMockRes();
    mw(makeReq(), res as unknown as express.Response, () => {
      nextCalled = true;
    });
    return { nextCalled, statusCode: res.statusCode, retryAfter: res.headers.get("retry-after") };
  };

  const policyMw = createHttpRateLimitMiddleware(policyLimiter, {
    scope: "admin policy",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });
  const claimMw = createHttpRateLimitMiddleware(claimLimiter, {
    scope: "admin claim",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });
  const statusMw = createHttpRateLimitMiddleware(statusLimiter, {
    scope: "provider status",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });
  const stateMw = createHttpRateLimitMiddleware(stateLimiter, {
    scope: "admin state",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });
  const logoutMw = createHttpRateLimitMiddleware(logoutLimiter, {
    scope: "admin logout",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });

  // Exhaust policy bucket -> claim bucket must stay unaffected
  assert.equal(invoke(policyMw).nextCalled, true);
  const policyBlocked = invoke(policyMw);
  assert.equal(policyBlocked.nextCalled, false);
  assert.equal(policyBlocked.statusCode, 429);
  assert.ok(Number(policyBlocked.retryAfter) >= 1);
  assert.equal(invoke(claimMw).nextCalled, true);

  // Status, state, and logout limiters enforce 429 independently
  for (const mw of [statusMw, stateMw, logoutMw]) {
    assert.equal(invoke(mw).nextCalled, true);
    const blocked = invoke(mw);
    assert.equal(blocked.nextCalled, false);
    assert.equal(blocked.statusCode, 429);
    assert.ok(Number(blocked.retryAfter) >= 1);
  }
});

test("WebSocket safeSendWsJson handles send/serialization failures and header auth takes priority over query string", () => {
  let cleanupCalls = 0;
  const throwingWs = {
    readyState: 1,
    OPEN: 1,
    send() {
      throw new Error("EPIPE broken socket");
    },
  };
  assert.equal(safeSendWsJson(throwingWs, { type: "ready" }, () => (cleanupCalls += 1)), false);
  assert.equal(cleanupCalls, 1);

  const closedWs = {
    readyState: 3,
    OPEN: 1,
    send() {
      throw new Error("Should not send when closed");
    },
  };
  assert.equal(safeSendWsJson(closedWs, { type: "ready" }, () => (cleanupCalls += 1)), false);
  assert.equal(cleanupCalls, 1);

  const circular: Record<string, unknown> = { type: "bad" };
  circular.self = circular;
  assert.equal(safeSendWsJson(throwingWs, circular, () => (cleanupCalls += 1)), false);
  assert.equal(cleanupCalls, 2);

  // Token extraction prefers Authorization Bearer > Sec-WebSocket-Protocol > query param
  const cfg = resolveAppAuthConfig({
    ANKITA_SESSION_SECRET: "test-session-secret-0123456789abcdef",
  });
  const protoToken = issueAppSessionToken(cfg, Date.now(), "web").token;
  assert.equal(
    extractWebSocketSessionToken({
      headers: { "sec-websocket-protocol": `${WS_AUTH_PROTOCOL_PREFIX}${protoToken}` },
      url: "/api/live?token=should-not-win",
    }),
    protoToken
  );
  assert.equal(
    extractWebSocketSessionToken({
      headers: {
        authorization: "Bearer bearer-wins",
        "sec-websocket-protocol": `${WS_AUTH_PROTOCOL_PREFIX}${protoToken}`,
      },
      url: "/api/live?token=query-loses",
    }),
    "bearer-wins"
  );
});
