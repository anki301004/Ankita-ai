import type { AppAuthConfig } from "./appAuth.ts";
import type { FirebaseSecurityConfig } from "./firebaseAuth.ts";
import type { SharedRateLimitConfig } from "./sharedRateLimit.ts";

// ============================================================================
// ANKITA AI — PRODUCTION CONFIGURATION VALIDATOR & SECRET-FREE STATUS REPORT
// Reports missing critical configuration cleanly without printing any secret
// values, API keys, URLs with credentials, or signing material.
// ============================================================================

export interface ProductionConfigReport {
  isProduction: boolean;
  warnings: string[];
  summary: {
    authMode: AppAuthConfig["mode"];
    sessionSecretConfigured: boolean;
    sessionSecretStrong: boolean;
    adminPasscodeConfigured: boolean;
    vaultSecretsKeyConfigured: boolean;
    firebaseConfigured: boolean;
    firebaseAuthRequired: boolean;
    firebaseAppCheckEnforce: boolean;
    rateLimitStoreMode: SharedRateLimitConfig["storeMode"];
    redisConfigured: boolean;
  };
}

export function evaluateProductionConfig(input: {
  env?: NodeJS.ProcessEnv;
  appAuth: AppAuthConfig;
  firebase: FirebaseSecurityConfig;
  sharedRateLimit: SharedRateLimitConfig;
}): ProductionConfigReport {
  const env = input.env ?? process.env;
  const isProduction = (env.NODE_ENV || "").trim().toLowerCase() === "production";
  const warnings: string[] = [];

  const rawSessionSecret = env.ANKITA_SESSION_SECRET?.trim() || "";
  const sessionSecretConfigured = input.appAuth.usesConfiguredSecret;
  const sessionSecretStrong = rawSessionSecret.length >= 32;
  const adminPasscodeConfigured = Boolean(env.ANKITA_ADMIN_PASSCODE?.trim());
  const vaultSecretsKeyConfigured = Boolean(env.ANKITA_SECRETS_KEY?.trim());

  if (!sessionSecretConfigured) {
    warnings.push(
      isProduction
        ? "ANKITA_SESSION_SECRET is missing or shorter than 16 chars; ephemeral in-memory signing key is active (sessions will NOT persist across restarts or instances)."
        : "ANKITA_SESSION_SECRET is not set; using ephemeral in-memory signing key for local development."
    );
  } else if (!sessionSecretStrong) {
    warnings.push(
      "ANKITA_SESSION_SECRET is shorter than 32 characters; use at least 32 random bytes in production Secret Manager."
    );
  }

  if (!adminPasscodeConfigured) {
    warnings.push(
      "ANKITA_ADMIN_PASSCODE is not set; provider admin login and mutation endpoints intentionally fail closed (503)."
    );
  }

  if (isProduction && !vaultSecretsKeyConfigured) {
    warnings.push(
      "ANKITA_SECRETS_KEY is not set; encrypted vault relies on ephemeral container disk (.ankita-secrets/). Use Secret Manager for production keys."
    );
  }

  if (!input.firebase.isConfigured) {
    warnings.push(
      input.firebase.authRequired || input.firebase.appCheckEnforce
        ? "Firebase enforcement is enabled, but FIREBASE_PROJECT_ID and server credentials are missing; enforced routes will fail closed (503)."
        : "Firebase Admin credentials are not configured; real Firebase user auth and Play Integrity App Check verification are inactive."
    );
  }

  if (input.appAuth.mode === "required" && !input.firebase.isConfigured) {
    warnings.push(
      "APP_AUTH_MODE=required is active without Firebase verification; POST /api/auth/session will fail closed (503) to block anonymous token issuance."
    );
  }

  if (!input.sharedRateLimit.redisUrlConfigured) {
    warnings.push(
      isProduction
        ? "REDIS_URL is not set; rate limiting is local to each container instance and NOT globally coordinated across Cloud Run scaling."
        : "REDIS_URL is not set; using bounded local in-memory rate limiting."
    );
  }

  return {
    isProduction,
    warnings,
    summary: {
      authMode: input.appAuth.mode,
      sessionSecretConfigured,
      sessionSecretStrong,
      adminPasscodeConfigured,
      vaultSecretsKeyConfigured,
      firebaseConfigured: input.firebase.isConfigured,
      firebaseAuthRequired: input.firebase.authRequired,
      firebaseAppCheckEnforce: input.firebase.appCheckEnforce,
      rateLimitStoreMode: input.sharedRateLimit.storeMode,
      redisConfigured: input.sharedRateLimit.redisUrlConfigured,
    },
  };
}
