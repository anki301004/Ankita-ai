import { test } from "node:test";
import assert from "node:assert/strict";
import http from "http";
import type express from "express";
import { WebSocket, WebSocketServer } from "ws";
import { ZeroCostApiManager, redactSecrets } from "../src/server/apiManager.ts";
import {
  SlidingWindowRateLimiter,
  createHttpRateLimitMiddleware,
  resolveAiRateLimitConfig,
} from "../src/server/rateLimit.ts";
import {
  createAppAuthMiddleware,
  extractWebSocketSessionToken,
  issueAppSessionToken,
  resolveAppAuthConfig,
  verifyAppSessionToken,
} from "../src/server/appAuth.ts";
import {
  attachWsHeartbeat,
  parseSafeWsJsonMessage,
  resolveWsSecurityConfig,
} from "../src/server/wsSecurity.ts";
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

test("admin claim fails closed when ANKITA_ADMIN_PASSCODE is missing or already configured", () => {
  const unsetMgr = new ZeroCostApiManager({ env: {} });
  assert.equal(unsetMgr.getAdminAuthState().mode, "setup_disabled");

  const claimWhenMissing = unsetMgr.claimAdminPassword("AttackerPass123!");
  assert.equal(claimWhenMissing.ok, false);
  assert.equal(claimWhenMissing.statusCode, 503);
  assert.equal(claimWhenMissing.token, undefined);

  const loginWhenMissing = unsetMgr.loginAdmin("AttackerPass123!");
  assert.equal(loginWhenMissing.ok, false);
  assert.equal(loginWhenMissing.statusCode, 503);

  const configuredMgr = new ZeroCostApiManager({
    env: { ANKITA_ADMIN_PASSCODE: "RealServerPass!2026" },
  });
  assert.equal(configuredMgr.getAdminAuthState().mode, "env_configured");

  const takeoverAttempt = configuredMgr.claimAdminPassword("OverwritePass999!");
  assert.equal(takeoverAttempt.ok, false);
  assert.equal(takeoverAttempt.statusCode, 403);
  assert.equal(takeoverAttempt.token, undefined);

  // Wrong passwords of different lengths rejected securely
  assert.equal(configuredMgr.loginAdmin("").ok, false);
  assert.equal(configuredMgr.loginAdmin("short").ok, false);
  assert.equal(configuredMgr.loginAdmin("RealServerPass!2026-extra").ok, false);
  assert.equal(configuredMgr.loginAdmin("RealServerPass!2026-extra").statusCode, 401);

  // Valid passcode succeeds and produces a verifiable 64-hex token
  const loginOk = configuredMgr.loginAdmin("RealServerPass!2026");
  assert.equal(loginOk.ok, true);
  assert.match(loginOk.token || "", /^[0-9a-f]{64}$/);
  assert.equal(configuredMgr.verifyAdminToken(`Bearer ${loginOk.token}`), true);
  assert.equal(configuredMgr.verifyAdminToken("Bearer not-a-real-token"), false);
});

test("rate limit defaults cover bridge, free lookups, auth session, and admin routes with 429 + Retry-After", () => {
  const cfg = resolveAiRateLimitConfig({});
  assert.equal(cfg.bridgeReadMax, 60);
  assert.equal(cfg.bridgeWriteMax, 15);
  assert.equal(cfg.freeLookupMax, 30);
  assert.equal(cfg.authSessionMax, 10);
  assert.equal(cfg.adminMax, 30);

  const bridgeWriteLimiter = new SlidingWindowRateLimiter({ maxRequests: 2, windowMs: 60_000 });
  const mw = createHttpRateLimitMiddleware(bridgeWriteLimiter, {
    scope: "bridge action",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });

  const makeReq = () =>
    ({
      method: "POST",
      headers: { "x-forwarded-for": "198.51.100.42" },
      socket: { remoteAddress: "127.0.0.1" },
    }) as unknown as express.Request;

  for (let i = 0; i < 2; i += 1) {
    let nextCalled = false;
    const res = createMockRes();
    mw(makeReq(), res as unknown as express.Response, () => {
      nextCalled = true;
    });
    assert.equal(nextCalled, true);
  }

  let blockedNext = false;
  const blockedRes = createMockRes();
  mw(makeReq(), blockedRes as unknown as express.Response, () => {
    blockedNext = true;
  });
  assert.equal(blockedNext, false);
  assert.equal(blockedRes.statusCode, 429);
  assert.ok(Number(blockedRes.headers.get("retry-after")) >= 1);
});

test("app session auth issues HMAC tokens, rejects tampered/expired tokens, and enforces optional vs required mode", () => {
  const optionalCfg = resolveAppAuthConfig({
    APP_AUTH_MODE: "optional",
    APP_SESSION_TTL_MS: "60000",
  });
  assert.equal(optionalCfg.mode, "optional");
  assert.equal(optionalCfg.usesConfiguredSecret, false);

  const requiredCfg = resolveAppAuthConfig({
    APP_AUTH_MODE: "required",
    ANKITA_SESSION_SECRET: "unit-test-signing-secret-0123456789",
    APP_SESSION_TTL_MS: "60000",
  });
  assert.equal(requiredCfg.mode, "required");
  assert.equal(requiredCfg.usesConfiguredSecret, true);

  const t0 = Date.now();
  const issued = issueAppSessionToken(requiredCfg, t0, "android");
  assert.ok(issued.sessionId.startsWith("ses_android_"));
  assert.equal(verifyAppSessionToken(issued.token, requiredCfg, t0 + 1000).valid, true);
  assert.equal(verifyAppSessionToken(issued.token, requiredCfg, t0 + 61_000).reason, "expired");

  const tampered = `${issued.token.slice(0, -1)}${issued.token.endsWith("a") ? "b" : "a"}`;
  assert.equal(verifyAppSessionToken(tampered, requiredCfg, t0 + 1000).valid, false);

  // WebSocket query token extraction works
  assert.equal(
    extractWebSocketSessionToken({
      headers: {},
      url: `/api/live?token=${encodeURIComponent(issued.token)}`,
    }),
    issued.token
  );

  // Optional mode permits anonymous requests, rejects invalid tokens
  const optMw = createAppAuthMiddleware(optionalCfg);
  let anonAllowed = false;
  optMw(
    { method: "POST", headers: {} } as unknown as express.Request,
    createMockRes() as unknown as express.Response,
    () => {
      anonAllowed = true;
    }
  );
  assert.equal(anonAllowed, true);

  const optBadRes = createMockRes();
  let optBadNext = false;
  optMw(
    { method: "POST", headers: { authorization: "Bearer bad.token" } } as unknown as express.Request,
    optBadRes as unknown as express.Response,
    () => {
      optBadNext = true;
    }
  );
  assert.equal(optBadNext, false);
  assert.equal(optBadRes.statusCode, 401);

  // Required mode blocks anonymous requests with 401 and allows valid tokens
  const reqMw = createAppAuthMiddleware(requiredCfg);
  const reqMissingRes = createMockRes();
  let reqMissingNext = false;
  reqMw(
    { method: "POST", headers: {} } as unknown as express.Request,
    reqMissingRes as unknown as express.Response,
    () => {
      reqMissingNext = true;
    }
  );
  assert.equal(reqMissingNext, false);
  assert.equal(reqMissingRes.statusCode, 401);

  let reqValidNext = false;
  reqMw(
    {
      method: "POST",
      headers: { authorization: `Bearer ${issued.token}` },
    } as unknown as express.Request,
    createMockRes() as unknown as express.Response,
    () => {
      reqValidNext = true;
    }
  );
  assert.equal(reqValidNext, true);
});

test("WebSocket payload limit closes oversized messages with 1009 and safe parser blocks prototype keys", async () => {
  const wsCfg = resolveWsSecurityConfig({});
  assert.equal(wsCfg.maxPayloadBytes, 1_048_576);
  assert.equal(wsCfg.heartbeatIntervalMs, 30_000);

  // Safe JSON parser checks
  assert.equal(parseSafeWsJsonMessage("not-json"), null);
  assert.equal(parseSafeWsJsonMessage("[1,2,3]"), null);
  assert.equal(parseSafeWsJsonMessage('{"__proto__":{"polluted":true}}'), null);
  assert.equal(parseSafeWsJsonMessage('{"type":"ping"}', 8), null);
  assert.deepEqual(parseSafeWsJsonMessage('{"type":"interrupt"}'), { type: "interrupt" });

  // Live ws server enforces maxPayload (code 1009)
  const server = http.createServer();
  const wss = new WebSocketServer({ server, path: "/api/live", maxPayload: 1024 });
  wss.on("connection", (ws) => {
    ws.on("error", () => {
      // Expected WS_ERR_UNSUPPORTED_MESSAGE_LENGTH on oversized frame; ws closes with 1009
    });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  assert.ok(addr && typeof addr === "object");

  try {
    const closeCode = await new Promise<number>((resolve, reject) => {
      const client = new WebSocket(`ws://127.0.0.1:${addr.port}/api/live`);
      client.on("open", () => {
        client.send(JSON.stringify({ type: "text", text: "x".repeat(4096) }));
      });
      client.on("close", (code) => resolve(code));
      client.on("error", (err) => {
        // ws may emit error right before close(1009); wait for close
        if (!String(err.message).includes("1009")) reject(err);
      });
    });
    assert.equal(closeCode, 1009);
  } finally {
    await new Promise<void>((resolve) => wss.close(() => server.close(() => resolve())));
  }
});

test("attachWsHeartbeat pings active clients and terminates stale clients on missed pong", () => {
  type Handler = () => void;
  const listeners = new Map<string, Handler[]>();
  const fakeWss = {
    clients: new Set<unknown>(),
    on(event: string, cb: (...args: unknown[]) => void) {
      const arr = listeners.get(event) || [];
      arr.push(cb as Handler);
      listeners.set(event, arr);
    },
  };

  let staleCleaned = 0;
  const heartbeat = attachWsHeartbeat(
    fakeWss as unknown as Pick<WebSocketServer, "clients" | "on">,
    60_000,
    () => {
      staleCleaned += 1;
    }
  );

  let pings = 0;
  let terminated = 0;
  let pongCb: (() => void) | null = null;
  const client = {
    readyState: 1,
    OPEN: 1,
    ping() {
      pings += 1;
    },
    terminate() {
      terminated += 1;
    },
    on(event: "pong" | "close", cb: () => void) {
      if (event === "pong") pongCb = cb;
    },
  };

  fakeWss.clients.add(client);
  for (const cb of listeners.get("connection") || []) {
    (cb as unknown as (ws: unknown) => void)(client);
  }

  // First sweep sends ping (alive becomes false)
  assert.equal(heartbeat.sweep(), 0);
  assert.equal(pings, 1);
  assert.equal(terminated, 0);

  // Client responds with pong -> stays alive on next sweep
  pongCb!();
  assert.equal(heartbeat.sweep(), 0);
  assert.equal(pings, 2);
  assert.equal(terminated, 0);

  // Client misses pong -> terminated and stale cleanup invoked
  assert.equal(heartbeat.sweep(), 1);
  assert.equal(terminated, 1);
  assert.equal(staleCleaned, 1);

  heartbeat.stop();
});

test("redactSecrets strips API keys, passcodes, auth headers, cookies, Cloudflare tokens, and URL query secrets", () => {
  const sample = [
    "AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123456",
    "gsk_SecretGroqKeyValue987654321",
    "cfut_CloudflareTokenValue99887766",
    "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abcdef",
    "Proxy-Authorization: Basic dXNlcjpwYXNzMTIz",
    "x-goog-api-key: hidden-google-key",
    "cookie: session=supersecret",
    "passcode=MyAdminPass99",
    "https://example.com/api?key=QuerySecretKey123&ok=1",
  ].join(" | ");

  const redacted = redactSecrets(sample, ["MyCustomEnvPass"]);
  assert.ok(!redacted.includes("AIzaSy"));
  assert.ok(!redacted.includes("gsk_Secret"));
  assert.ok(!redacted.includes("cfut_Cloudflare"));
  assert.ok(!redacted.includes("eyJhbGci"));
  assert.ok(!redacted.includes("dXNlcjpwYXNzMTIz"));
  assert.ok(!redacted.includes("hidden-google-key"));
  assert.ok(!redacted.includes("supersecret"));
  assert.ok(!redacted.includes("MyAdminPass99"));
  assert.ok(!redacted.includes("QuerySecretKey123"));

  const mgr = new ZeroCostApiManager({ env: { ANKITA_ADMIN_PASSCODE: "SecretAdminCode42" } });
  const mgrRedacted = mgr.redactErrorText(new Error("Boom SecretAdminCode42 leaked"));
  assert.ok(!mgrRedacted.includes("SecretAdminCode42"));
  assert.ok(mgrRedacted.includes("[REDACTED_SECRET]"));
});
