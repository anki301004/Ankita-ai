import type http from "http";
import type express from "express";
import {
  getFirstHeaderValue,
  isTrustedProxyRequest,
  type OriginPolicyConfig,
} from "./originSecurity.ts";

export interface RateLimitResult {
  allowed: boolean;
  limit: number;
  remaining: number;
  retryAfterSec: number;
  resetAtMs: number;
}

export interface AiRateLimitConfig {
  windowMs: number;
  trustProxyHops: number;
  chatMax: number;
  heavyMax: number;
  ttsMax: number;
  voicesMax: number;
  bridgeReadMax: number;
  bridgeWriteMax: number;
  freeLookupMax: number;
  authSessionMax: number;
  adminMax: number;
  adminPolicyMax: number;
  providerStatusMax: number;
  adminStateMax: number;
  adminLogoutMax: number;
  wsConnectMax: number;
  wsMaxConcurrentPerIp: number;
  wsMaxConcurrentTotal: number;
  maxBuckets: number;
}

function parsePositiveInt(
  raw: string | undefined,
  fallback: number,
  min = 1,
  max = 100_000
): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) return fallback;
  return Math.max(min, Math.min(max, parsed));
}

export function resolveAiRateLimitConfig(
  env: NodeJS.ProcessEnv = process.env
): AiRateLimitConfig {
  return {
    windowMs: parsePositiveInt(env.RATE_LIMIT_WINDOW_MS, 60_000, 1_000, 3_600_000),
    trustProxyHops: parsePositiveInt(env.RATE_LIMIT_TRUST_PROXY_HOPS, 1, 0, 5),
    chatMax: parsePositiveInt(env.RATE_LIMIT_CHAT_PER_MIN, 20, 1, 10_000),
    heavyMax: parsePositiveInt(env.RATE_LIMIT_HEAVY_PER_MIN, 5, 1, 10_000),
    ttsMax: parsePositiveInt(env.RATE_LIMIT_TTS_PER_MIN, 10, 1, 10_000),
    voicesMax: parsePositiveInt(env.RATE_LIMIT_VOICES_PER_MIN, 30, 1, 10_000),
    bridgeReadMax: parsePositiveInt(env.RATE_LIMIT_BRIDGE_READ_PER_MIN, 60, 1, 10_000),
    bridgeWriteMax: parsePositiveInt(env.RATE_LIMIT_BRIDGE_WRITE_PER_MIN, 15, 1, 10_000),
    freeLookupMax: parsePositiveInt(env.RATE_LIMIT_FREE_PER_MIN, 30, 1, 10_000),
    authSessionMax: parsePositiveInt(env.RATE_LIMIT_AUTH_SESSION_PER_MIN, 10, 1, 10_000),
    adminMax: parsePositiveInt(env.RATE_LIMIT_ADMIN_PER_MIN, 30, 1, 10_000),
    adminPolicyMax: parsePositiveInt(env.RATE_LIMIT_ADMIN_POLICY_PER_MIN, 10, 1, 10_000),
    providerStatusMax: parsePositiveInt(env.RATE_LIMIT_PROVIDER_STATUS_PER_MIN, 30, 1, 10_000),
    adminStateMax: parsePositiveInt(env.RATE_LIMIT_ADMIN_STATE_PER_MIN, 30, 1, 10_000),
    adminLogoutMax: parsePositiveInt(env.RATE_LIMIT_ADMIN_LOGOUT_PER_MIN, 20, 1, 10_000),
    wsConnectMax: parsePositiveInt(env.RATE_LIMIT_WS_CONNECT_PER_MIN, 5, 1, 10_000),
    wsMaxConcurrentPerIp: parsePositiveInt(
      env.RATE_LIMIT_WS_MAX_CONCURRENT_PER_IP,
      2,
      1,
      500
    ),
    wsMaxConcurrentTotal: parsePositiveInt(
      env.RATE_LIMIT_WS_MAX_CONCURRENT_TOTAL,
      50,
      1,
      10_000
    ),
    maxBuckets: parsePositiveInt(env.RATE_LIMIT_MAX_BUCKETS, 10_000, 100, 200_000),
  };
}

function normalizeIp(raw: string | undefined): string {
  const cleaned = (raw || "").trim().toLowerCase();
  if (!cleaned) return "unknown";
  const unmapped = cleaned.startsWith("::ffff:") ? cleaned.slice(7) : cleaned;
  return unmapped.slice(0, 64);
}

/**
 * Safely extracts the client IP behind a known number of trusted proxies (Cloud Run = 1).
 *
 * Security note:
 * - On Cloud Run, Google Frontend appends the real client IP to X-Forwarded-For.
 * - With trustProxyHops = 1, we read the rightmost entry (never index 0), so a client
 *   cannot spoof its rate-limit bucket by sending a fake X-Forwarded-For header.
 * - If the immediate peer is NOT a trusted proxy, X-Forwarded-For is ignored entirely.
 */
export function extractClientIp(
  req: {
    ip?: string;
    headers: http.IncomingHttpHeaders;
    socket?: { remoteAddress?: string };
  },
  config: OriginPolicyConfig,
  trustProxyHops = 1
): string {
  // Prefer X-Forwarded-For right-to-left parsing when behind a trusted proxy
  if (trustProxyHops > 0 && isTrustedProxyRequest(req, config)) {
    const rawXff = req.headers["x-forwarded-for"];
    const joined = Array.isArray(rawXff) ? rawXff.join(",") : rawXff || "";
    const parts = joined
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
    if (parts.length > 0) {
      const idx = Math.max(0, parts.length - trustProxyHops);
      return normalizeIp(parts[idx]);
    }
    const firstReal = getFirstHeaderValue(req.headers["x-real-ip"]);
    if (firstReal) return normalizeIp(firstReal);
  }

  // Fallback to Express-resolved req.ip (when available) or direct socket peer address
  return normalizeIp(req.ip || req.socket?.remoteAddress || "unknown");
}

export class SlidingWindowRateLimiter {
  private readonly maxRequests: number;
  private readonly windowMs: number;
  private readonly maxBuckets: number;
  private readonly buckets = new Map<string, number[]>();
  private opsSinceSweep = 0;

  constructor(options: {
    maxRequests: number;
    windowMs: number;
    maxBuckets?: number;
  }) {
    this.maxRequests = options.maxRequests;
    this.windowMs = options.windowMs;
    this.maxBuckets = options.maxBuckets ?? 10_000;
  }

  check(key: string, now = Date.now()): RateLimitResult {
    this.opsSinceSweep += 1;
    if (this.opsSinceSweep >= 500 || this.buckets.size > this.maxBuckets) {
      this.sweep(now);
      this.opsSinceSweep = 0;
    }

    const bucketKey = key.slice(0, 128) || "unknown";
    const cutoff = now - this.windowMs;
    const recent = (this.buckets.get(bucketKey) || []).filter((t) => t > cutoff);

    if (recent.length >= this.maxRequests) {
      const oldest = recent[0];
      const resetAtMs = oldest + this.windowMs;
      const retryAfterSec = Math.max(1, Math.ceil((resetAtMs - now) / 1000));
      // Keep map LRU-ish by refreshing key order
      this.buckets.delete(bucketKey);
      this.buckets.set(bucketKey, recent);
      return {
        allowed: false,
        limit: this.maxRequests,
        remaining: 0,
        retryAfterSec,
        resetAtMs,
      };
    }

    recent.push(now);
    this.buckets.delete(bucketKey);
    this.buckets.set(bucketKey, recent);

    // Hard memory bound: evict oldest keys if map still exceeds maxBuckets
    while (this.buckets.size > this.maxBuckets) {
      const firstKey = this.buckets.keys().next().value;
      if (firstKey === undefined) break;
      this.buckets.delete(firstKey);
    }

    const oldest = recent[0];
    const resetAtMs = oldest + this.windowMs;
    return {
      allowed: true,
      limit: this.maxRequests,
      remaining: Math.max(0, this.maxRequests - recent.length),
      retryAfterSec: 0,
      resetAtMs,
    };
  }

  sweep(now = Date.now()): void {
    const cutoff = now - this.windowMs;
    for (const [k, timestamps] of this.buckets.entries()) {
      const filtered = timestamps.filter((t) => t > cutoff);
      if (filtered.length === 0) {
        this.buckets.delete(k);
      } else {
        this.buckets.set(k, filtered);
      }
    }
  }

  get bucketCount(): number {
    return this.buckets.size;
  }
}

export function createHttpRateLimitMiddleware(
  limiter: SlidingWindowRateLimiter,
  options: {
    scope: string;
    originPolicy: OriginPolicyConfig;
    trustProxyHops: number;
  }
): express.RequestHandler {
  return (req, res, next) => {
    // Allow CORS preflight requests so Capacitor/web clients do not burn quota on OPTIONS
    if (req.method === "OPTIONS") {
      next();
      return;
    }

    const ip = extractClientIp(req, options.originPolicy, options.trustProxyHops);
    const result = limiter.check(ip);

    res.setHeader("X-RateLimit-Limit", String(result.limit));
    res.setHeader("X-RateLimit-Remaining", String(result.remaining));
    res.setHeader("X-RateLimit-Reset", String(Math.ceil(result.resetAtMs / 1000)));

    if (!result.allowed) {
      res.setHeader("Retry-After", String(result.retryAfterSec));
      res.status(429).json({
        error: `Too many ${options.scope} requests. Please wait ${result.retryAfterSec}s and try again.`,
        retryAfterSec: result.retryAfterSec,
      });
      return;
    }

    next();
  };
}

export interface WsAcquireResult {
  allowed: boolean;
  statusCode: number;
  retryAfterSec: number;
  reason: string;
  release: () => void;
}

export class WebSocketConnectionLimiter {
  private readonly connectLimiter: SlidingWindowRateLimiter;
  private readonly maxConcurrentPerIp: number;
  private readonly maxConcurrentTotal: number;
  private readonly activePerIp = new Map<string, number>();
  private activeTotal = 0;

  constructor(options: {
    maxConnectsPerWindow: number;
    windowMs: number;
    maxConcurrentPerIp: number;
    maxConcurrentTotal: number;
    maxBuckets?: number;
  }) {
    this.connectLimiter = new SlidingWindowRateLimiter({
      maxRequests: options.maxConnectsPerWindow,
      windowMs: options.windowMs,
      maxBuckets: options.maxBuckets,
    });
    this.maxConcurrentPerIp = options.maxConcurrentPerIp;
    this.maxConcurrentTotal = options.maxConcurrentTotal;
  }

  tryAcquire(ipRaw: string, now = Date.now()): WsAcquireResult {
    const ip = normalizeIp(ipRaw);
    const noop = () => undefined;

    if (this.activeTotal >= this.maxConcurrentTotal) {
      return {
        allowed: false,
        statusCode: 503,
        retryAfterSec: 10,
        reason: "Live voice capacity reached. Please retry shortly.",
        release: noop,
      };
    }

    const currentForIp = this.activePerIp.get(ip) || 0;
    if (currentForIp >= this.maxConcurrentPerIp) {
      return {
        allowed: false,
        statusCode: 429,
        retryAfterSec: 10,
        reason: "Too many concurrent live voice connections from this IP.",
        release: noop,
      };
    }

    const rate = this.connectLimiter.check(ip, now);
    if (!rate.allowed) {
      return {
        allowed: false,
        statusCode: 429,
        retryAfterSec: rate.retryAfterSec,
        reason: "Too many live voice connection attempts. Please retry shortly.",
        release: noop,
      };
    }

    this.activePerIp.set(ip, currentForIp + 1);
    this.activeTotal += 1;

    let released = false;
    const release = () => {
      if (released) return;
      released = true;
      this.activeTotal = Math.max(0, this.activeTotal - 1);
      const latest = (this.activePerIp.get(ip) || 0) - 1;
      if (latest <= 0) {
        this.activePerIp.delete(ip);
      } else {
        this.activePerIp.set(ip, latest);
      }
    };

    return {
      allowed: true,
      statusCode: 101,
      retryAfterSec: 0,
      reason: "OK",
      release,
    };
  }

  getActiveTotal(): number {
    return this.activeTotal;
  }

  getActiveForIp(ipRaw: string): number {
    return this.activePerIp.get(normalizeIp(ipRaw)) || 0;
  }
}
