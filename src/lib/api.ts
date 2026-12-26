import { clearClientAuthSession, hasRegisteredIdentityProvider, mergeClientAuthHeaders } from "./authClient";

const ABSOLUTE_HTTP_RE = /^https?:\/\//i;
const PASSTHROUGH_SCHEME_RE = /^(?:data:|blob:|mailto:|tel:|sms:|intent:|about:)/i;

interface ImportMetaWithEnv {
  env?: {
    VITE_API_BASE_URL?: string;
  };
}

/**
 * Safely reads VITE_API_BASE_URL in both Vite builds and Node test runners.
 */
function readConfiguredApiBaseUrl(): string {
  const env = (import.meta as ImportMeta & ImportMetaWithEnv).env;
  const raw = env?.VITE_API_BASE_URL;
  return typeof raw === "string" ? raw : "";
}

/**
 * Normalizes a backend base URL (origin + optional subpath) without trailing slashes.
 * Returns "" when unset, blank, or not a valid http(s) URL.
 */
export function normalizeApiBaseUrl(raw?: string | null): string {
  if (!raw) return "";
  const trimmed = raw.trim();
  if (!trimmed) return "";

  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return "";
  }

  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    return "";
  }

  const normalizedPath = parsed.pathname.replace(/\/+$/, "");
  return `${parsed.origin}${normalizedPath}`;
}

/**
 * Returns the normalized VITE_API_BASE_URL configured at Vite build time,
 * or "" when running in local/same-origin development mode.
 */
export function getApiBaseUrl(): string {
  return normalizeApiBaseUrl(readConfiguredApiBaseUrl());
}

/**
 * Resolves a backend REST path against VITE_API_BASE_URL when configured.
 * - Preserves relative "/api/..." URLs when VITE_API_BASE_URL is absent.
 * - Never rewrites absolute http(s) URLs (including local 127.0.0.1:8765 bridge
 *   and external third-party URLs) or data:/blob: URLs.
 */
export function resolveApiUrl(path: string, baseUrl?: string): string {
  if (!path) return path;
  if (ABSOLUTE_HTTP_RE.test(path) || PASSTHROUGH_SCHEME_RE.test(path)) {
    return path;
  }

  const normalizedPath = path.startsWith("/") ? path : `/${path}`;
  const base =
    baseUrl !== undefined ? normalizeApiBaseUrl(baseUrl) : getApiBaseUrl();

  if (!base) {
    return normalizedPath;
  }

  return `${base}${normalizedPath}`;
}

/**
 * Drop-in wrapper around fetch() that resolves backend-relative paths through
 * resolveApiUrl(), attaches in-memory auth / App Check headers when a client
 * identity provider is registered (without overriding explicit headers such as
 * admin Bearer tokens), and clears expired session tokens on HTTP 401.
 */
export async function apiFetch(path: string, init?: RequestInit): Promise<Response> {
  const resolved = resolveApiUrl(path);
  const isBackendPath = !ABSOLUTE_HTTP_RE.test(path) && !PASSTHROUGH_SCHEME_RE.test(path);
  const isSessionPath = path === "/api/auth/session" || path.startsWith("/api/auth/session?");

  if (!isBackendPath || isSessionPath || !hasRegisteredIdentityProvider()) {
    return fetch(resolved, init);
  }

  const headers = await mergeClientAuthHeaders(
    init?.headers,
    resolveApiUrl("/api/auth/session")
  );
  const res = await fetch(resolved, { ...init, headers });
  if (res.status === 401 && !new Headers(init?.headers).has("Authorization")) {
    clearClientAuthSession();
  }
  return res;
}

/**
 * Resolves a WebSocket endpoint path against VITE_API_BASE_URL when configured,
 * converting https:// -> wss:// and http:// -> ws://.
 * Falls back to window.location when VITE_API_BASE_URL is absent.
 */
export function resolveWebSocketUrl(path: string, baseUrl?: string): string {
  const normalizedPath = path.startsWith("/") ? path : `/${path}`;
  const base =
    baseUrl !== undefined ? normalizeApiBaseUrl(baseUrl) : getApiBaseUrl();

  if (base) {
    const parsed = new URL(base);
    const wsProtocol = parsed.protocol === "https:" ? "wss:" : "ws:";
    const basePath = parsed.pathname.replace(/\/+$/, "");
    return `${wsProtocol}//${parsed.host}${basePath}${normalizedPath}`;
  }

  if (typeof window !== "undefined") {
    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    return `${proto}//${window.location.host}${normalizedPath}`;
  }

  return `ws://localhost${normalizedPath}`;
}
