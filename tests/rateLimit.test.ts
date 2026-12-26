import { test } from "node:test";
import assert from "node:assert/strict";
import type express from "express";
import {
  SlidingWindowRateLimiter,
  WebSocketConnectionLimiter,
  createHttpRateLimitMiddleware,
  extractClientIp,
  resolveAiRateLimitConfig,
} from "../src/server/rateLimit.ts";
import type { OriginPolicyConfig } from "../src/server/originSecurity.ts";

const CLOUD_RUN_POLICY: OriginPolicyConfig = {
  configuredAppOrigin: "https://ankita.example.run.app",
  pairedSharedOrigin: null,
  managedHostingProxy: true,
};

const DIRECT_POLICY: OriginPolicyConfig = {
  configuredAppOrigin: null,
  pairedSharedOrigin: null,
  managedHostingProxy: false,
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

test("resolveAiRateLimitConfig parses valid overrides and falls back safely", () => {
  const defaults = resolveAiRateLimitConfig({});
  assert.equal(defaults.windowMs, 60_000);
  assert.equal(defaults.trustProxyHops, 1);
  assert.equal(defaults.chatMax, 20);
  assert.equal(defaults.heavyMax, 5);
  assert.equal(defaults.ttsMax, 10);
  assert.equal(defaults.voicesMax, 30);
  assert.equal(defaults.wsConnectMax, 5);
  assert.equal(defaults.wsMaxConcurrentPerIp, 2);
  assert.equal(defaults.wsMaxConcurrentTotal, 50);

  const custom = resolveAiRateLimitConfig({
    RATE_LIMIT_CHAT_PER_MIN: "50",
    RATE_LIMIT_HEAVY_PER_MIN: "invalid",
    RATE_LIMIT_TTS_PER_MIN: "-5",
    RATE_LIMIT_WS_MAX_CONCURRENT_PER_IP: "2",
    RATE_LIMIT_TRUST_PROXY_HOPS: "2",
  });
  assert.equal(custom.chatMax, 50);
  assert.equal(custom.heavyMax, 5);
  assert.equal(custom.ttsMax, 1); // clamped to min 1
  assert.equal(custom.wsMaxConcurrentPerIp, 2);
  assert.equal(custom.trustProxyHops, 2);
});

test("extractClientIp resists X-Forwarded-For spoofing behind Cloud Run and untrusted peers", () => {
  // Cloud Run appends real client IP to X-Forwarded-For; trustProxyHops=1 reads rightmost entry
  const spoofedReq = {
    headers: { "x-forwarded-for": "1.2.3.4, 203.0.113.50" },
    socket: { remoteAddress: "169.254.1.1" },
  };
  assert.equal(extractClientIp(spoofedReq, CLOUD_RUN_POLICY, 1), "203.0.113.50");
  assert.equal(extractClientIp(spoofedReq, CLOUD_RUN_POLICY, 2), "1.2.3.4");

  // Untrusted public peer attempting to spoof X-Forwarded-For must be ignored
  const directUntrusted = {
    headers: { "x-forwarded-for": "198.51.100.77" },
    socket: { remoteAddress: "::ffff:198.51.100.99" },
  };
  assert.equal(extractClientIp(directUntrusted, DIRECT_POLICY, 1), "198.51.100.99");

  // Trusted loopback proxy honors X-Forwarded-For
  const localProxy = {
    headers: { "x-forwarded-for": "203.0.113.9" },
    socket: { remoteAddress: "127.0.0.1" },
  };
  assert.equal(extractClientIp(localProxy, DIRECT_POLICY, 1), "203.0.113.9");
});

test("SlidingWindowRateLimiter allows legitimate traffic, blocks excess, resets, and bounds memory", () => {
  const limiter = new SlidingWindowRateLimiter({
    maxRequests: 3,
    windowMs: 10_000,
    maxBuckets: 2,
  });

  const t0 = 1_000_000;
  assert.equal(limiter.check("ip-a", t0).allowed, true);
  assert.equal(limiter.check("ip-a", t0 + 100).remaining, 1);
  assert.equal(limiter.check("ip-a", t0 + 200).allowed, true);

  const blocked = limiter.check("ip-a", t0 + 300);
  assert.equal(blocked.allowed, false);
  assert.equal(blocked.remaining, 0);
  assert.ok(blocked.retryAfterSec >= 1 && blocked.retryAfterSec <= 10);

  // Separate IP is unaffected
  assert.equal(limiter.check("ip-b", t0 + 300).allowed, true);

  // Adding a 3rd IP evicts oldest bucket to enforce memory cap
  assert.equal(limiter.check("ip-c", t0 + 400).allowed, true);
  assert.ok(limiter.bucketCount <= 2);

  // Window reset lets ip-a back in cleanly
  assert.equal(limiter.check("ip-a", t0 + 10_500).allowed, true);
});

test("HTTP rate limit middleware returns 429 with Retry-After, exposes headers, and skips OPTIONS", () => {
  const limiter = new SlidingWindowRateLimiter({ maxRequests: 2, windowMs: 60_000 });
  const mw = createHttpRateLimitMiddleware(limiter, {
    scope: "AI",
    originPolicy: CLOUD_RUN_POLICY,
    trustProxyHops: 1,
  });

  const makeReq = (method: string, xff: string) =>
    ({
      method,
      headers: { "x-forwarded-for": xff },
      socket: { remoteAddress: "127.0.0.1" },
    }) as unknown as express.Request;

  // OPTIONS preflight must never consume quota
  let optNext = false;
  const optRes = createMockRes();
  mw(makeReq("OPTIONS", "203.0.113.10"), optRes as unknown as express.Response, () => {
    optNext = true;
  });
  assert.equal(optNext, true);

  // 2 allowed requests for 203.0.113.10
  for (let i = 0; i < 2; i += 1) {
    let called = false;
    const res = createMockRes();
    mw(makeReq("POST", "203.0.113.10"), res as unknown as express.Response, () => {
      called = true;
    });
    assert.equal(called, true);
    assert.equal(res.headers.get("x-ratelimit-limit"), "2");
  }

  // 3rd request blocked with 429 + Retry-After (even if spoofed prefix changes!)
  let blockedNext = false;
  const blockedRes = createMockRes();
  mw(
    makeReq("POST", "9.9.9.9, 203.0.113.10"),
    blockedRes as unknown as express.Response,
    () => {
      blockedNext = true;
    }
  );
  assert.equal(blockedNext, false);
  assert.equal(blockedRes.statusCode, 429);
  assert.ok(Number(blockedRes.headers.get("retry-after")) >= 1);
  assert.equal(
    (blockedRes.body as { retryAfterSec?: number }).retryAfterSec,
    Number(blockedRes.headers.get("retry-after"))
  );

  // Different real client IP is allowed
  let otherNext = false;
  const otherRes = createMockRes();
  mw(makeReq("POST", "203.0.113.20"), otherRes as unknown as express.Response, () => {
    otherNext = true;
  });
  assert.equal(otherNext, true);
});

test("WebSocketConnectionLimiter enforces per-IP concurrency, total cap, connect bursts, and idempotent release", () => {
  const wsLimiter = new WebSocketConnectionLimiter({
    maxConnectsPerWindow: 3,
    windowMs: 60_000,
    maxConcurrentPerIp: 2,
    maxConcurrentTotal: 3,
  });

  const t0 = 2_000_000;
  const l1 = wsLimiter.tryAcquire("203.0.113.1", t0);
  const l2 = wsLimiter.tryAcquire("203.0.113.1", t0 + 10);
  assert.equal(l1.allowed, true);
  assert.equal(l2.allowed, true);
  assert.equal(wsLimiter.getActiveForIp("203.0.113.1"), 2);

  // 3rd concurrent socket from same IP rejected with 429
  const l3 = wsLimiter.tryAcquire("203.0.113.1", t0 + 20);
  assert.equal(l3.allowed, false);
  assert.equal(l3.statusCode, 429);
  assert.ok(l3.retryAfterSec >= 1);

  // Different IP gets the last global slot (total = 3)
  const lOther = wsLimiter.tryAcquire("203.0.113.2", t0 + 30);
  assert.equal(lOther.allowed, true);
  assert.equal(wsLimiter.getActiveTotal(), 3);

  // Global cap rejects 4th connection with 503
  const lCap = wsLimiter.tryAcquire("203.0.113.3", t0 + 40);
  assert.equal(lCap.allowed, false);
  assert.equal(lCap.statusCode, 503);

  // Release is idempotent (double-calling never underflows counts)
  l1.release();
  l1.release();
  assert.equal(wsLimiter.getActiveForIp("203.0.113.1"), 1);
  assert.equal(wsLimiter.getActiveTotal(), 2);

  // Reconnect burst hits rate limit (3rd connect within window succeeds, 4th fails with 429)
  const lReconnect = wsLimiter.tryAcquire("203.0.113.1", t0 + 50);
  assert.equal(lReconnect.allowed, true);
  lReconnect.release();
  const lBurst = wsLimiter.tryAcquire("203.0.113.1", t0 + 60);
  assert.equal(lBurst.allowed, false);
  assert.equal(lBurst.statusCode, 429);
  assert.ok(lBurst.retryAfterSec >= 1);

  l2.release();
  lOther.release();
  assert.equal(wsLimiter.getActiveTotal(), 0);
});
