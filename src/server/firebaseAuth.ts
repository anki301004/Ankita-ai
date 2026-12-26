import type http from "http";
import type express from "express";
import { initializeApp, cert, applicationDefault, getApps, type App } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getAppCheck } from "firebase-admin/app-check";
import { extractBearerToken } from "./appAuth.ts";

// ============================================================================
// ANKITA AI — REAL FIREBASE AUTHENTICATION & APP CHECK VERIFICATION
// - Verifies Firebase ID tokens via Firebase Admin SDK (signature, issuer,
//   audience, expiry, project identity, and optional revocation check).
// - Verifies Firebase App Check tokens (Play Integrity / reCAPTCHA) strictly
//   from the official X-Firebase-AppCheck header.
// - Never trusts client-supplied uid, userId, deviceId, or raw integrity claims.
// - Never fakes verification when Firebase credentials are unavailable.
// ============================================================================

export interface FirebaseSecurityConfig {
  projectId: string | null;
  expectedAppId: string | null;
  serviceAccountJsonConfigured: boolean;
  googleAppCredentialsConfigured: boolean;
  adcConfigured: boolean;
  authRequired: boolean;
  appCheckEnforce: boolean;
  checkRevoked: boolean;
  isConfigured: boolean;
}

export interface VerifiedFirebaseUser {
  uid: string;
  email?: string;
  emailVerified?: boolean;
  signInProvider?: string;
  projectId?: string;
  appCheckVerified: boolean;
  appCheckAppId?: string;
}

export interface FirebaseTokenVerifyResult {
  valid: boolean;
  user?: Omit<VerifiedFirebaseUser, "appCheckVerified" | "appCheckAppId">;
  reason?:
    | "missing"
    | "not_configured"
    | "malformed"
    | "expired"
    | "revoked"
    | "wrong_project"
    | "invalid_token";
}

export interface AppCheckVerifyResult {
  valid: boolean;
  appId?: string;
  reason?: "missing" | "not_configured" | "malformed" | "wrong_app" | "invalid_app_check";
}

export interface FirebaseAdminVerifier {
  readonly configured: boolean;
  verifyIdToken: (idToken: string) => Promise<FirebaseTokenVerifyResult>;
  verifyAppCheckToken: (appCheckToken: string) => Promise<AppCheckVerifyResult>;
}

const MAX_JWT_LENGTH = 4096;
const APP_CHECK_HEADER = "x-firebase-appcheck";

function parseBool(raw: string | undefined, fallback = false): boolean {
  if (!raw || !raw.trim()) return fallback;
  const lower = raw.trim().toLowerCase();
  if (lower === "true" || lower === "1" || lower === "yes") return true;
  if (lower === "false" || lower === "0" || lower === "no") return false;
  return fallback;
}

export function resolveFirebaseSecurityConfig(
  env: NodeJS.ProcessEnv = process.env
): FirebaseSecurityConfig {
  const projectId = env.FIREBASE_PROJECT_ID?.trim() || null;
  const expectedAppId = env.FIREBASE_EXPECTED_APP_ID?.trim() || null;
  const rawServiceAccount = env.FIREBASE_SERVICE_ACCOUNT_JSON?.trim() || "";
  const rawAdc = env.GOOGLE_APPLICATION_CREDENTIALS?.trim() || "";
  const serviceAccountJsonConfigured = rawServiceAccount.length > 0;
  const googleAppCredentialsConfigured = rawAdc.length > 0;
  const adcConfigured =
    googleAppCredentialsConfigured ||
    parseBool(env.FIREBASE_USE_ADC, false) ||
    Boolean(env.K_SERVICE?.trim());
  const isConfigured = Boolean(
    projectId && (serviceAccountJsonConfigured || adcConfigured)
  );
  return {
    projectId,
    expectedAppId,
    serviceAccountJsonConfigured,
    googleAppCredentialsConfigured,
    adcConfigured,
    authRequired: parseBool(env.FIREBASE_AUTH_REQUIRED, false),
    appCheckEnforce: parseBool(env.FIREBASE_APP_CHECK_ENFORCE, false),
    checkRevoked: parseBool(env.FIREBASE_CHECK_REVOKED, false),
    isConfigured,
  };
}

/**
 * Returns true if the token structurally resembles a 3-segment JWT (Firebase ID token)
 * rather than a 2-segment ANKITA HMAC app session token.
 */
export function isJwtFormat(token: string | undefined): boolean {
  if (!token) return false;
  const trimmed = token.trim();
  if (!trimmed || trimmed.length > MAX_JWT_LENGTH) return false;
  const parts = trimmed.split(".");
  return parts.length === 3 && parts.every((p) => p.length > 0 && /^[A-Za-z0-9\-_]+$/.test(p));
}

export function extractAppCheckHeader(
  headers: http.IncomingHttpHeaders
): string | undefined {
  const raw = headers[APP_CHECK_HEADER];
  const value = Array.isArray(raw) ? raw[0] : raw;
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim();
  return trimmed || undefined;
}

function classifyFirebaseError(err: unknown): "expired" | "revoked" | "invalid_token" {
  const code = String((err as { code?: unknown } | null)?.code || "").toLowerCase();
  if (code.includes("expired")) return "expired";
  if (code.includes("revoked")) return "revoked";
  return "invalid_token";
}

function initFirebaseAdminApp(
  config: FirebaseSecurityConfig,
  env: NodeJS.ProcessEnv
): App | null {
  if (!config.isConfigured || !config.projectId) {
    return null;
  }
  const existing = getApps().find((a) => a.name === "ankita-auth");
  if (existing) return existing;

  try {
    const rawSa = env.FIREBASE_SERVICE_ACCOUNT_JSON?.trim();
    if (rawSa) {
      const parsed = JSON.parse(rawSa) as {
        project_id?: string;
        client_email?: string;
        private_key?: string;
      };
      if (!parsed.client_email || !parsed.private_key) {
        return null;
      }
      if (parsed.project_id && parsed.project_id !== config.projectId) {
        return null;
      }
      return initializeApp(
        {
          credential: cert({
            projectId: config.projectId,
            clientEmail: parsed.client_email,
            privateKey: parsed.private_key.replace(/\\n/g, "\n"),
          }),
          projectId: config.projectId,
        },
        "ankita-auth"
      );
    }

    if (config.adcConfigured) {
      return initializeApp(
        {
          credential: applicationDefault(),
          projectId: config.projectId,
        },
        "ankita-auth"
      );
    }
    return null;
  } catch {
    // Never log service account JSON or initialization details that could contain secrets.
    return null;
  }
}

/**
 * Creates a real Firebase Admin SDK verifier. When Firebase credentials are missing
 * or invalid, returns a fail-closed unconfigured verifier (never fakes success).
 */
export function createFirebaseAdminVerifier(
  config: FirebaseSecurityConfig,
  env: NodeJS.ProcessEnv = process.env
): FirebaseAdminVerifier {
  const app = initFirebaseAdminApp(config, env);
  if (!app || !config.projectId) {
    return {
      configured: false,
      async verifyIdToken() {
        return { valid: false, reason: "not_configured" };
      },
      async verifyAppCheckToken() {
        return { valid: false, reason: "not_configured" };
      },
    };
  }

  const adminAuth = getAuth(app);
  const adminAppCheck = getAppCheck(app);
  const expectedProjectId = config.projectId;
  const expectedIssuer = `https://securetoken.google.com/${expectedProjectId}`;

  return {
    configured: true,
    async verifyIdToken(idToken: string): Promise<FirebaseTokenVerifyResult> {
      const trimmed = (idToken || "").trim();
      if (!trimmed) return { valid: false, reason: "missing" };
      if (!isJwtFormat(trimmed)) return { valid: false, reason: "malformed" };
      try {
        const decoded = await adminAuth.verifyIdToken(trimmed, config.checkRevoked);
        if (decoded.aud !== expectedProjectId || decoded.iss !== expectedIssuer) {
          return { valid: false, reason: "wrong_project" };
        }
        const nowSec = Math.floor(Date.now() / 1000);
        if (typeof decoded.exp !== "number" || decoded.exp <= nowSec) {
          return { valid: false, reason: "expired" };
        }
        if (!decoded.uid || typeof decoded.uid !== "string") {
          return { valid: false, reason: "invalid_token" };
        }
        return {
          valid: true,
          user: {
            uid: decoded.uid,
            email: typeof decoded.email === "string" ? decoded.email : undefined,
            emailVerified: Boolean(decoded.email_verified),
            signInProvider:
              typeof decoded.firebase?.sign_in_provider === "string"
                ? decoded.firebase.sign_in_provider
                : undefined,
            projectId: decoded.aud,
          },
        };
      } catch (err) {
        return { valid: false, reason: classifyFirebaseError(err) };
      }
    },
    async verifyAppCheckToken(appCheckToken: string): Promise<AppCheckVerifyResult> {
      const trimmed = (appCheckToken || "").trim();
      if (!trimmed) return { valid: false, reason: "missing" };
      if (!isJwtFormat(trimmed)) return { valid: false, reason: "malformed" };
      try {
        const verified = await adminAppCheck.verifyToken(trimmed);
        if (config.expectedAppId && verified.appId !== config.expectedAppId) {
          return { valid: false, reason: "wrong_app" };
        }
        return { valid: true, appId: verified.appId };
      } catch {
        return { valid: false, reason: "invalid_app_check" };
      }
    },
  };
}

const REQUEST_USER_KEY = Symbol("ankitaVerifiedUser");

export function attachAuthenticatedUser(
  req: express.Request,
  user: VerifiedFirebaseUser
): void {
  (req as unknown as Record<symbol, VerifiedFirebaseUser>)[REQUEST_USER_KEY] = user;
}

export function getAuthenticatedUser(
  req: express.Request
): VerifiedFirebaseUser | null {
  return (req as unknown as Record<symbol, VerifiedFirebaseUser | undefined>)[REQUEST_USER_KEY] ?? null;
}

export interface FirebaseAuthMiddlewareOptions {
  config: FirebaseSecurityConfig;
  verifier: FirebaseAdminVerifier;
  /** Override whether verified Firebase identity is mandatory on this route. */
  requireAuth?: boolean;
  /** Override whether App Check token is mandatory on this route. */
  requireAppCheck?: boolean;
  /** Allow 2-segment ANKITA HMAC session tokens to pass through to appAuthMiddleware. */
  allowAppSessionToken?: boolean;
}

/**
 * Reusable Express middleware enforcing server-verified Firebase ID tokens
 * and optional/enforced Firebase App Check attestations.
 * Never trusts client-supplied user IDs, device IDs, or raw integrity claims.
 */
export function createFirebaseAuthMiddleware(
  options: FirebaseAuthMiddlewareOptions
): express.RequestHandler {
  const mustAuth = options.requireAuth ?? options.config.authRequired;
  const mustAppCheck = options.requireAppCheck ?? options.config.appCheckEnforce;
  const allowSessionFallback = options.allowAppSessionToken ?? true;

  return async (req, res, next) => {
    if (req.method === "OPTIONS") {
      next();
      return;
    }

    // 1. Firebase App Check verification (official X-Firebase-AppCheck header only)
    const appCheckHeader = extractAppCheckHeader(req.headers);
    let appCheckVerified = false;
    let appCheckAppId: string | undefined;

    if (appCheckHeader) {
      if (!options.verifier.configured) {
        if (mustAppCheck) {
          res.status(503).json({
            error: "App Check enforcement is enabled, but Firebase verification is not configured.",
          });
          return;
        }
      } else {
        const acRes = await options.verifier.verifyAppCheckToken(appCheckHeader);
        if (!acRes.valid) {
          res.status(401).json({
            error: "Invalid Firebase App Check token.",
          });
          return;
        }
        appCheckVerified = true;
        appCheckAppId = acRes.appId;
      }
    } else if (mustAppCheck) {
      res.status(options.verifier.configured ? 401 : 503).json({
        error: options.verifier.configured
          ? "Firebase App Check token required."
          : "App Check enforcement is enabled, but Firebase verification is not configured.",
      });
      return;
    }

    // 2. Firebase ID token verification (Authorization: Bearer <jwt>)
    const bearerToken = extractBearerToken(req.headers.authorization);
    if (!bearerToken) {
      if (mustAuth) {
        res.status(options.verifier.configured ? 401 : 503).json({
          error: options.verifier.configured
            ? "Authentication required. Sign in to obtain a verified Firebase ID token."
            : "Authentication is required, but Firebase Admin verification is not configured on the server.",
        });
        return;
      }
      next();
      return;
    }

    // If the bearer token is a 2-segment app session token and this route accepts it,
    // pass control to appAuthMiddleware for HMAC verification.
    if (allowSessionFallback && !isJwtFormat(bearerToken) && bearerToken.split(".").length === 2) {
      if (mustAuth) {
        res.status(401).json({
          error: "A verified Firebase ID token is required for this endpoint.",
        });
        return;
      }
      next();
      return;
    }

    if (!options.verifier.configured) {
      if (mustAuth) {
        res.status(503).json({
          error: "Firebase Admin verification is not configured on the server.",
        });
        return;
      }
      // In optional mode without Firebase config, reject blatantly malformed auth headers
      // rather than silently ignoring them, unless they look like valid 3-part JWTs.
      if (!isJwtFormat(bearerToken)) {
        res.status(401).json({ error: "Malformed Authorization Bearer token." });
        return;
      }
      next();
      return;
    }

    const tokenRes = await options.verifier.verifyIdToken(bearerToken);
    if (!tokenRes.valid || !tokenRes.user) {
      const status = tokenRes.reason === "wrong_project" ? 403 : 401;
      const message =
        tokenRes.reason === "expired"
          ? "Firebase ID token expired. Please refresh your sign-in session."
          : tokenRes.reason === "revoked"
          ? "Firebase session has been revoked. Please sign in again."
          : tokenRes.reason === "wrong_project"
          ? "Firebase token does not belong to this project."
          : "Invalid Firebase ID token.";
      res.status(status).json({ error: message });
      return;
    }

    attachAuthenticatedUser(req, {
      ...tokenRes.user,
      appCheckVerified,
      appCheckAppId,
    });
    next();
  };
}
