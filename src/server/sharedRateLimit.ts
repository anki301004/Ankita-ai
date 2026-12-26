import type express from "express";
import { createClient } from "redis";
import {
  SlidingWindowRateLimiter,
  extractClientIp,
  type RateLimitResult,
} from "./rateLimit.ts";
import type { OriginPolicyConfig } from "./originSecurity.ts";

// ============================================================================
// ANKITA AI — SHARED REDIS-COMPATIBLE RATE LIMITER WITH SAFE LOCAL FALLBACK
// - Uses an atomic Lua INCR + PEXPIRE + PTTL script so limits coordinate
//   atomically across all Cloud Run instances when REDIS_URL is configured.
// - Never logs REDIS_URL or Redis credentials.
// - Falls back safely to a bounded SlidingWindowRateLimiter if Redis is
//   unavailable or times out (never unbounded memory).
// - Reports honestly whether protection is "redis" or local-only.
// ============================================================================

export type RateLimitStoreMode = "auto" | "redis" | "memory";
export type EffectiveRateLimitBackend = "redis" | "memory" | "memory_fallback";

export interface SharedRateLimitConfig {
  storeMode: RateLimitStoreMode;
  redisUrlConfigured: boolean;
  redisKeyPrefix: string;
  connectTimeoutMs: number;
  commandTimeoutMs: number;
}

export interface RedisEvalClient {
  isReady: boolean;
  connect: () => Promise<unknown>;
  eval: (
    script: string,
    options: { keys: string[]; arguments: string[] }
  ) => Promise<unknown>;
  quit: () => Promise<unknown>;
  on?: (event: string, listener: (...args: unknown[]) => void) => unknown;
}

export const ATOMIC_RATE_LIMIT_LUA = `
local count = redis.call('INCR', KEYS[1])
if count == 1 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
local ttl = redis.call('PTTL', KEYS[1])
if ttl < 0 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
  ttl = tonumber(ARGV[1])
end
return {count, ttl}
`.trim();

function parseBoundedInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) return fallback;
  return Math.max(min, Math.min(max, parsed));
}

export function resolveSharedRateLimitConfig(
  env: NodeJS.ProcessEnv = process.env
): SharedRateLimitConfig {
  const rawMode = (env.RATE_LIMIT_STORE || "auto").trim().toLowerCase();
  const storeMode: RateLimitStoreMode =
    rawMode === "redis" || rawMode === "memory" ? rawMode : "auto";
  const redisUrlConfigured = Boolean(env.REDIS_URL?.trim());
  const rawPrefix = (env.RATE_LIMIT_REDIS_PREFIX || "ankita:rl:").trim();
  const redisKeyPrefix = rawPrefix.replace(/[^a-zA-Z0-9:_-]/g, "").slice(0, 48) || "ankita:rl:";
  return {
    storeMode,
    redisUrlConfigured,
    redisKeyPrefix,
    connectTimeoutMs: parseBoundedInt(env.REDIS_CONNECT_TIMEOUT_MS, 2_000, 250, 15_000),
    commandTimeoutMs: parseBoundedInt(env.REDIS_COMMAND_TIMEOUT_MS, 500, 50, 5_000),
  };
}

export class SharedRateLimitClientManager {
  private readonly config: SharedRateLimitConfig;
  private readonly client: RedisEvalClient | null;
  private connectPromise: Promise<boolean> | null = null;
  private lastErrorAt = 0;
  private readonly retryBackoffMs = 15_000;

  constructor(
    config: SharedRateLimitConfig,
    injectedClient?: RedisEvalClient | null,
    env: NodeJS.ProcessEnv = process.env
  ) {
    this.config = config;
    const shouldUseRedis =
      config.storeMode === "redis" ||
      (config.storeMode === "auto" && (Boolean(injectedClient) || config.redisUrlConfigured));

    if (!shouldUseRedis) {
      this.client = null;
      return;
    }

    if (injectedClient !== undefined) {
      this.client = injectedClient;
      return;
    }

    const redisUrl = env.REDIS_URL?.trim();
    if (!redisUrl) {
      this.client = null;
      return;
    }

    const realClient = createClient({
      url: redisUrl,
      socket: {
        connectTimeout: config.connectTimeoutMs,
        reconnectStrategy: (retries) => Math.min(retries * 500, 5_000),
      },
    });
    // Swallow background connection errors so credentials/URLs are never printed to stderr.
    realClient.on("error", () => {
      this.lastErrorAt = Date.now();
    });
    this.client = realClient as unknown as RedisEvalClient;
  }

  public isRedisConfigured(): boolean {
    return this.client !== null;
  }

  public isRedisReady(): boolean {
    return Boolean(this.client?.isReady);
  }

  public getEffectiveBackend(): EffectiveRateLimitBackend {
    if (!this.client) return "memory";
    return this.client.isReady ? "redis" : "memory_fallback";
  }

  public async ensureConnected(): Promise<boolean> {
    if (!this.client) return false;
    if (this.client.isReady) return true;
    if (Date.now() - this.lastErrorAt < this.retryBackoffMs) return false;
    if (this.connectPromise) return this.connectPromise;

    this.connectPromise = (async () => {
      try {
        await withTimeout(this.client!.connect(), this.config.connectTimeoutMs);
        return Boolean(this.client!.isReady);
      } catch {
        this.lastErrorAt = Date.now();
        return false;
      } finally {
        this.connectPromise = null;
      }
    })();

    return this.connectPromise;
  }

  public async checkAtomic(
    scope: string,
    key: string,
    maxRequests: number,
    windowMs: number,
    now = Date.now()
  ): Promise<RateLimitResult | null> {
    if (!this.client) return null;
    const ready = await this.ensureConnected();
    if (!ready) return null;

    const safeScope = scope.toLowerCase().replace(/[^a-z0-9:_-]/g, "_").slice(0, 32) || "api";
    const safeKey = key.replace(/[^a-zA-Z0-9.:_-]/g, "_").slice(0, 128) || "unknown";
    const redisKey = `${this.config.redisKeyPrefix}${safeScope}:${safeKey}`;

    try {
      const raw = await withTimeout(
        this.client.eval(ATOMIC_RATE_LIMIT_LUA, {
          keys: [redisKey],
          arguments: [String(windowMs)],
        }),
        this.config.commandTimeoutMs
      );
      if (!Array.isArray(raw) || raw.length < 2) {
        return null;
      }
      const count = Number(raw[0]);
      const ttlMs = Math.max(0, Number(raw[1]));
      if (!Number.isFinite(count) || !Number.isFinite(ttlMs)) {
        return null;
      }
      const allowed = count <= maxRequests;
      const resetAtMs = now + (ttlMs > 0 ? ttlMs : windowMs);
      const retryAfterSec = allowed ? 0 : Math.max(1, Math.ceil(ttlMs / 1000));
      return {
        allowed,
        limit: maxRequests,
        remaining: Math.max(0, maxRequests - count),
        retryAfterSec,
        resetAtMs,
      };
    } catch {
      this.lastErrorAt = Date.now();
      return null;
    }
  }

  public async close(): Promise<void> {
    if (!this.client || !this.client.isReady) return;
    try {
      await this.client.quit();
    } catch {
      // Ignore shutdown errors cleanly
    }
  }
}

function withTimeout<T>(promise: Promise<T>, timeoutMs: number): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => {
      reject(new Error("timeout"));
    }, timeoutMs);
    if (typeof timer.unref === "function") {
      timer.unref();
    }
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (err) => {
        clearTimeout(timer);
        reject(err);
      }
    );
  });
}

export interface HybridHttpRateLimitOptions {
  scope: string;
  maxRequests: number;
  windowMs: number;
  localLimiter: SlidingWindowRateLimiter;
  sharedClient: SharedRateLimitClientManager;
  originPolicy: OriginPolicyConfig;
  trustProxyHops: number;
}

/**
 * Checks the atomic Redis shared rate limiter first when configured and healthy,
 * falling back cleanly to the bounded local SlidingWindowRateLimiter if Redis
 * is unconfigured, offline, or times out.
 */
export async function checkHybridRateLimit(
  options: HybridHttpRateLimitOptions,
  key: string,
  now = Date.now()
): Promise<{ result: RateLimitResult; backend: EffectiveRateLimitBackend }> {
  if (options.sharedClient.isRedisConfigured()) {
    const shared = await options.sharedClient.checkAtomic(
      options.scope,
      key,
      options.maxRequests,
      options.windowMs,
      now
    );
    if (shared) {
      return { result: shared, backend: "redis" };
    }
    return { result: options.localLimiter.check(key, now), backend: "memory_fallback" };
  }
  return { result: options.localLimiter.check(key, now), backend: "memory" };
}

export function createHybridHttpRateLimitMiddleware(
  options: HybridHttpRateLimitOptions
): express.RequestHandler {
  return async (req, res, next) => {
    if (req.method === "OPTIONS") {
      next();
      return;
    }

    const ip = extractClientIp(req, options.originPolicy, options.trustProxyHops);
    const { result } = await checkHybridRateLimit(options, ip);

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
