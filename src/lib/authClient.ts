// ============================================================================
// ANKITA AI — MEMORY-ONLY WEB & ANDROID CLIENT AUTHENTICATION HELPER
// - Never stores sensitive auth/session tokens in localStorage or sessionStorage.
// - Never logs Authorization headers, Firebase ID tokens, or App Check tokens.
// - Obtains short-lived backend sessions only after a registered identity
//   provider returns a verified Firebase ID token.
// - Supplies WebSocket auth strictly via Sec-WebSocket-Protocol (no ?token=).
// ============================================================================

export const WS_AUTH_PROTOCOL_PREFIX = "ankita-auth.";

export interface ClientIdentityCredentials {
  firebaseIdToken: string;
  appCheckToken?: string;
}

export type ClientIdentityProvider = () => Promise<ClientIdentityCredentials | null>;

interface CachedAppSession {
  token: string;
  expiresAtMs: number;
}

const SESSION_REFRESH_SKEW_MS = 60_000;

let identityProvider: ClientIdentityProvider | null = null;
let cachedSession: CachedAppSession | null = null;
let inflightSessionPromise: Promise<string | null> | null = null;

export function registerClientIdentityProvider(provider: ClientIdentityProvider | null): void {
  identityProvider = provider;
  if (!provider) {
    clearClientAuthSession();
  }
}

export function hasRegisteredIdentityProvider(): boolean {
  return identityProvider !== null;
}

export function clearClientAuthSession(): void {
  cachedSession = null;
  inflightSessionPromise = null;
}

export function getCachedAppSessionToken(nowMs = Date.now()): string | null {
  if (!cachedSession) return null;
  if (cachedSession.expiresAtMs - SESSION_REFRESH_SKEW_MS <= nowMs) {
    cachedSession = null;
    return null;
  }
  return cachedSession.token;
}

export async function getClientIdentityCredentials(): Promise<ClientIdentityCredentials | null> {
  if (!identityProvider) return null;
  try {
    const creds = await identityProvider();
    if (!creds || !creds.firebaseIdToken?.trim()) return null;
    return {
      firebaseIdToken: creds.firebaseIdToken.trim(),
      appCheckToken: creds.appCheckToken?.trim() || undefined,
    };
  } catch {
    return null;
  }
}

/**
 * Exchanges a verified Firebase ID token (+ optional App Check token) for a
 * short-lived backend HMAC session token held strictly in memory.
 * Returns null safely when no identity provider is registered.
 */
export async function ensureAppSessionToken(
  sessionEndpointUrl: string,
  fetchImpl: typeof fetch = fetch,
  nowMs = Date.now()
): Promise<string | null> {
  const existing = getCachedAppSessionToken(nowMs);
  if (existing) return existing;
  if (!identityProvider) return null;
  if (inflightSessionPromise) return inflightSessionPromise;

  inflightSessionPromise = (async () => {
    const creds = await getClientIdentityCredentials();
    if (!creds) return null;
    const headers: Record<string, string> = {
      "Content-Type": "application/json",
      Authorization: `Bearer ${creds.firebaseIdToken}`,
    };
    if (creds.appCheckToken) {
      headers["X-Firebase-AppCheck"] = creds.appCheckToken;
    }
    try {
      const res = await fetchImpl(sessionEndpointUrl, {
        method: "POST",
        headers,
        body: JSON.stringify({ client: "ankita_app" }),
      });
      if (!res.ok) {
        if (res.status === 401 || res.status === 403) {
          clearClientAuthSession();
        }
        return null;
      }
      const data = (await res.json()) as {
        token?: unknown;
        expiresInSec?: unknown;
      };
      if (typeof data.token !== "string" || !data.token.trim()) {
        return null;
      }
      const ttlMs =
        typeof data.expiresInSec === "number" && Number.isFinite(data.expiresInSec) && data.expiresInSec > 0
          ? data.expiresInSec * 1000
          : 3_600_000;
      cachedSession = {
        token: data.token.trim(),
        expiresAtMs: Date.now() + ttlMs,
      };
      return cachedSession.token;
    } catch {
      return null;
    } finally {
      inflightSessionPromise = null;
    }
  })();

  return inflightSessionPromise;
}

/**
 * Returns WebSocket subprotocols carrying the in-memory session token
 * without exposing any token in the URL query string.
 */
export function getWebSocketAuthProtocols(nowMs = Date.now()): string[] {
  const token = getCachedAppSessionToken(nowMs);
  return token ? [`${WS_AUTH_PROTOCOL_PREFIX}${token}`] : [];
}

/**
 * Merges in-memory auth and App Check headers into an outgoing RequestInit
 * without overriding caller-supplied Authorization headers (e.g. admin Bearer token).
 */
export async function mergeClientAuthHeaders(
  existingHeaders?: HeadersInit,
  sessionEndpointUrl?: string,
  fetchImpl: typeof fetch = fetch
): Promise<Headers> {
  const merged = new Headers(existingHeaders);
  if (!identityProvider) return merged;

  const hasExplicitAuth = merged.has("Authorization");
  const creds = await getClientIdentityCredentials();
  if (creds?.appCheckToken && !merged.has("X-Firebase-AppCheck")) {
    merged.set("X-Firebase-AppCheck", creds.appCheckToken);
  }
  if (hasExplicitAuth) return merged;

  const sessionToken = sessionEndpointUrl
    ? await ensureAppSessionToken(sessionEndpointUrl, fetchImpl)
    : getCachedAppSessionToken();
  if (sessionToken) {
    merged.set("Authorization", `Bearer ${sessionToken}`);
  } else if (creds?.firebaseIdToken) {
    merged.set("Authorization", `Bearer ${creds.firebaseIdToken}`);
  }
  return merged;
}
