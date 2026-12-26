import crypto from "crypto";
import type http from "http";
import type express from "express";

export type AppAuthMode = "optional" | "required";

export interface AppAuthConfig {
  mode: AppAuthMode;
  sessionTtlMs: number;
  signingSecret: Buffer;
  /** True only if an explicit env secret was provided (false uses ephemeral random bytes). */
  usesConfiguredSecret: boolean;
}

export interface AppSessionTokenPayload {
  sub: string;
  iat: number;
  exp: number;
  purpose: "ankita_app_session";
}

export interface AppSessionIssueResult {
  token: string;
  sessionId: string;
  expiresAt: string;
  expiresInSec: number;
}

export interface AppTokenVerifyResult {
  valid: boolean;
  reason?: "missing" | "malformed" | "invalid_signature" | "expired" | "invalid_payload";
  payload?: AppSessionTokenPayload;
}

const DEFAULT_SESSION_TTL_MS = 60 * 60 * 1000; // 1 hour
const MIN_SESSION_TTL_MS = 60 * 1000; // 1 minute
const MAX_SESSION_TTL_MS = 24 * 60 * 60 * 1000; // 24 hours
const TOKEN_PURPOSE = "ankita_app_session";
const MAX_TOKEN_LENGTH = 512;

function parseBoundedInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) return fallback;
  return Math.max(min, Math.min(max, parsed));
}

export function resolveAppAuthConfig(env: NodeJS.ProcessEnv = process.env): AppAuthConfig {
  const rawMode = (env.APP_AUTH_MODE || "optional").trim().toLowerCase();
  const mode: AppAuthMode = rawMode === "required" ? "required" : "optional";
  const sessionTtlMs = parseBoundedInt(
    env.APP_SESSION_TTL_MS,
    DEFAULT_SESSION_TTL_MS,
    MIN_SESSION_TTL_MS,
    MAX_SESSION_TTL_MS
  );
  const configuredSecret = env.ANKITA_SESSION_SECRET?.trim();
  if (configuredSecret && configuredSecret.length >= 16) {
    return {
      mode,
      sessionTtlMs,
      signingSecret: crypto.createHash("sha256").update(configuredSecret, "utf8").digest(),
      usesConfiguredSecret: true,
    };
  }
  return {
    mode,
    sessionTtlMs,
    signingSecret: crypto.randomBytes(32),
    usesConfiguredSecret: false,
  };
}

function base64UrlEncode(buf: Buffer): string {
  return buf.toString("base64url");
}

function base64UrlDecode(str: string): Buffer | null {
  if (!str || !/^[A-Za-z0-9\-_]+$/.test(str)) return null;
  try {
    return Buffer.from(str, "base64url");
  } catch {
    return null;
  }
}

function computeSignature(bodyB64: string, secret: Buffer): Buffer {
  return crypto.createHmac("sha256", secret).update(bodyB64, "utf8").digest();
}

/**
 * Issues a short-lived HMAC-SHA256 app session token suitable for standalone
 * Capacitor Android and web clients without embedding permanent secrets in the APK.
 */
export function issueAppSessionToken(
  config: AppAuthConfig,
  nowMs = Date.now(),
  clientHint = "anon"
): AppSessionIssueResult {
  const safeHint = clientHint.replace(/[^a-zA-Z0-9_-]/g, "").slice(0, 16) || "anon";
  const sessionId = `ses_${safeHint}_${crypto.randomBytes(12).toString("hex")}`;
  const iat = Math.floor(nowMs / 1000);
  const exp = Math.floor((nowMs + config.sessionTtlMs) / 1000);
  const payload: AppSessionTokenPayload = {
    sub: sessionId,
    iat,
    exp,
    purpose: TOKEN_PURPOSE,
  };
  const bodyB64 = base64UrlEncode(Buffer.from(JSON.stringify(payload), "utf8"));
  const sigB64 = base64UrlEncode(computeSignature(bodyB64, config.signingSecret));
  return {
    token: `${bodyB64}.${sigB64}`,
    sessionId,
    expiresAt: new Date(exp * 1000).toISOString(),
    expiresInSec: Math.max(1, exp - iat),
  };
}

export function verifyAppSessionToken(
  rawToken: string | undefined,
  config: AppAuthConfig,
  nowMs = Date.now()
): AppTokenVerifyResult {
  const token = (rawToken || "").trim();
  if (!token) return { valid: false, reason: "missing" };
  if (token.length > MAX_TOKEN_LENGTH) return { valid: false, reason: "malformed" };

  const dotIdx = token.indexOf(".");
  if (dotIdx <= 0 || dotIdx !== token.lastIndexOf(".")) {
    return { valid: false, reason: "malformed" };
  }

  const bodyB64 = token.slice(0, dotIdx);
  const sigB64 = token.slice(dotIdx + 1);
  const providedSig = base64UrlDecode(sigB64);
  if (!providedSig) return { valid: false, reason: "malformed" };

  const expectedSig = computeSignature(bodyB64, config.signingSecret);
  const expectedSigB64 = base64UrlEncode(expectedSig);
  const providedSigB64Buf = Buffer.from(sigB64, "utf8");
  const expectedSigB64Buf = Buffer.from(expectedSigB64, "utf8");
  if (
    providedSig.length !== expectedSig.length ||
    !crypto.timingSafeEqual(providedSig, expectedSig) ||
    providedSigB64Buf.length !== expectedSigB64Buf.length ||
    !crypto.timingSafeEqual(providedSigB64Buf, expectedSigB64Buf)
  ) {
    return { valid: false, reason: "invalid_signature" };
  }

  const bodyBuf = base64UrlDecode(bodyB64);
  if (!bodyBuf) return { valid: false, reason: "malformed" };

  let parsed: unknown;
  try {
    parsed = JSON.parse(bodyBuf.toString("utf8"));
  } catch {
    return { valid: false, reason: "invalid_payload" };
  }

  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { valid: false, reason: "invalid_payload" };
  }

  const rec = parsed as Record<string, unknown>;
  if (
    rec.purpose !== TOKEN_PURPOSE ||
    typeof rec.sub !== "string" ||
    !rec.sub.startsWith("ses_") ||
    typeof rec.iat !== "number" ||
    typeof rec.exp !== "number" ||
    !Number.isFinite(rec.exp) ||
    !Number.isFinite(rec.iat)
  ) {
    return { valid: false, reason: "invalid_payload" };
  }

  const nowSec = Math.floor(nowMs / 1000);
  if (rec.exp <= nowSec) {
    return { valid: false, reason: "expired" };
  }

  return {
    valid: true,
    payload: {
      sub: rec.sub,
      iat: rec.iat,
      exp: rec.exp,
      purpose: TOKEN_PURPOSE,
    },
  };
}

export function extractBearerToken(authHeader: string | string[] | undefined): string | undefined {
  const raw = Array.isArray(authHeader) ? authHeader[0] : authHeader;
  if (typeof raw !== "string") return undefined;
  const match = raw.match(/^Bearer\s+(.+)$/i);
  return match ? match[1].trim() : undefined;
}

export const WS_AUTH_PROTOCOL_PREFIX = "ankita-auth.";

/**
 * Extracts a WebSocket session token preferring headers over URL query strings
 * so tokens are not exposed in proxy/server access logs where avoidable:
 *   1. Authorization: Bearer <token> (native clients / proxies)
 *   2. Sec-WebSocket-Protocol: ankita-auth.<token> (browser / WebView compatible)
 *   3. Legacy ?token=<token> query param fallback (kept for compatibility only)
 */
export function extractWebSocketSessionToken(req: Pick<http.IncomingMessage, "headers" | "url">): string | undefined {
  const bearer = extractBearerToken(req.headers.authorization);
  if (bearer) return bearer;

  const rawProto = req.headers["sec-websocket-protocol"];
  const protoHeader = Array.isArray(rawProto) ? rawProto.join(",") : rawProto;
  if (typeof protoHeader === "string" && protoHeader.trim()) {
    for (const entry of protoHeader.split(",")) {
      const trimmed = entry.trim();
      if (trimmed.startsWith(WS_AUTH_PROTOCOL_PREFIX)) {
        const token = trimmed.slice(WS_AUTH_PROTOCOL_PREFIX.length).trim();
        if (token) return token;
      }
    }
  }

  const rawUrl = req.url || "";
  const qIdx = rawUrl.indexOf("?");
  if (qIdx === -1) return undefined;
  try {
    const params = new URLSearchParams(rawUrl.slice(qIdx + 1));
    const qToken = params.get("token")?.trim();
    return qToken || undefined;
  } catch {
    return undefined;
  }
}

export interface AppAuthMiddlewareOptions {
  /** Returns true when a preceding server-side auth middleware (e.g. Firebase Admin) already verified the request. */
  isAlreadyAuthenticated?: (req: express.Request) => boolean;
}

export function createAppAuthMiddleware(
  config: AppAuthConfig,
  options?: AppAuthMiddlewareOptions
): express.RequestHandler {
  return (req, res, next) => {
    if (req.method === "OPTIONS") {
      next();
      return;
    }

    if (options?.isAlreadyAuthenticated?.(req)) {
      next();
      return;
    }

    const token = extractBearerToken(req.headers.authorization);
    if (!token) {
      if (config.mode === "required") {
        res.status(401).json({
          error: "App session authentication required. Obtain a session token from /api/auth/session.",
        });
        return;
      }
      next();
      return;
    }

    const verification = verifyAppSessionToken(token, config);
    if (!verification.valid) {
      res.status(401).json({
        error:
          verification.reason === "expired"
            ? "App session token expired. Please request a new session token."
            : "Invalid app session token.",
      });
      return;
    }

    next();
  };
}
