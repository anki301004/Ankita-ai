/**
 * Safe, non-destructive post-deployment smoke-test script for ANKITA Student AI Assistant.
 *
 * Verifies:
 *  - GET /api/health
 *  - GET /api/providers/status (including secret-leak scan without printing secrets)
 *  - Protected endpoint unauthenticated behavior (GET /api/voices)
 *  - Protected endpoint malformed Bearer rejection (GET /api/voices)
 *  - Protected endpoint authenticated check (skipped if no credential env var is set)
 *  - WebSocket /api/live malformed token rejection
 *  - WebSocket /api/live unauthenticated behavior
 *  - WebSocket /api/live authenticated handshake (skipped if no credential env var is set)
 *
 * Usage:
 *   node scripts/smoke-test.ts --url https://your-service.run.app
 *   SMOKE_TEST_URL=https://your-service.run.app node scripts/smoke-test.ts
 *
 * Optional credential environment variables (NEVER passed as CLI arguments, NEVER printed):
 *   SMOKE_TEST_ID_TOKEN             Firebase ID token for authenticated checks
 *   SMOKE_TEST_SESSION_TOKEN        Backend HMAC session token for authenticated checks
 *   SMOKE_TEST_APP_CHECK_TOKEN      Firebase App Check token (X-Firebase-AppCheck header)
 *   SMOKE_TEST_EXPECT_AUTH_REQUIRED "true" to assert unauthenticated requests are rejected
 *   SMOKE_TEST_TIMEOUT_MS           Per-check timeout in ms (1000..60000, default 10000)
 *   SMOKE_TEST_ORIGIN               Optional Origin header for HTTP/WebSocket requests
 */

import path from "node:path";
import { pathToFileURL } from "node:url";
import WebSocket from "ws";

export type CheckStatus = "pass" | "fail" | "skip";

export interface SmokeCheckResult {
  name: string;
  status: CheckStatus;
  detail: string;
  durationMs: number;
}

export interface SmokeTestOptions {
  baseUrl: string;
  timeoutMs?: number;
  expectAuthRequired?: boolean;
  idToken?: string;
  sessionToken?: string;
  appCheckToken?: string;
  origin?: string;
  fetchImpl?: typeof fetch;
}

export interface SmokeTestSummary {
  baseUrl: string;
  results: SmokeCheckResult[];
  passed: number;
  failed: number;
  skipped: number;
}

const WS_AUTH_PROTOCOL_PREFIX = "ankita-auth.";
const DEFAULT_TIMEOUT_MS = 10_000;
const MIN_TIMEOUT_MS = 1_000;
const MAX_TIMEOUT_MS = 60_000;

const SECRET_LEAK_PATTERNS: Array<{ label: string; regex: RegExp }> = [
  { label: "Google API key pattern", regex: /AIza[0-9A-Za-z_-]{20,}/ },
  { label: "OpenAI/provider key pattern", regex: /\bsk-[A-Za-z0-9_-]{16,}/ },
  { label: "GitHub classic token pattern", regex: /\bghp_[A-Za-z0-9]{20,}/ },
  { label: "GitHub fine-grained token pattern", regex: /\bgithub_pat_[A-Za-z0-9_]{20,}/ },
  { label: "Groq key pattern", regex: /\bgsk_[A-Za-z0-9]{20,}/ },
  { label: "Private key material", regex: /"private_key"\s*:|BEGIN\s+(?:RSA\s+)?PRIVATE\s+KEY/i },
  { label: "Redis credential URI", regex: /rediss?:\/\/[^/\s:@]+:[^/\s@]+@/i },
];

export function validateBaseUrl(raw: string): { ok: true; url: string } | { ok: false; error: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { ok: false, error: "Backend URL is required (pass --url or set SMOKE_TEST_URL)." };
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return { ok: false, error: "Backend URL is not a valid absolute URL." };
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    return { ok: false, error: "Backend URL must use https:// or http://." };
  }
  if (parsed.username || parsed.password) {
    return { ok: false, error: "Backend URL must not contain embedded credentials." };
  }
  if (parsed.search || parsed.hash) {
    return { ok: false, error: "Backend URL must not contain query strings or fragments." };
  }
  const normalized = parsed.toString().replace(/\/+$/, "");
  return { ok: true, url: normalized };
}

export function clampTimeoutMs(raw: string | number | undefined): number {
  const num = typeof raw === "number" ? raw : Number(raw);
  if (!Number.isFinite(num)) return DEFAULT_TIMEOUT_MS;
  return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, Math.floor(num)));
}

export function scanForSecretLeaks(payloadText: string): string[] {
  const matches: string[] = [];
  for (const rule of SECRET_LEAK_PATTERNS) {
    if (rule.regex.test(payloadText)) {
      matches.push(rule.label);
    }
  }
  return matches;
}

function buildWebSocketUrl(baseUrl: string, wsPath: string): string {
  const parsed = new URL(baseUrl);
  parsed.protocol = parsed.protocol === "https:" ? "wss:" : "ws:";
  parsed.pathname = `${parsed.pathname.replace(/\/+$/, "")}${wsPath}`;
  parsed.search = "";
  parsed.hash = "";
  return parsed.toString();
}

function sanitizeErrorMessage(err: unknown): string {
  if (!(err instanceof Error)) return "Unexpected network or runtime error";
  if (err.name === "AbortError") return "Request timed out";
  // Never echo Authorization tokens or URLs with credentials
  return err.message
    .replace(/Bearer\s+\S+/gi, "Bearer [REDACTED]")
    .replace(/ankita-auth\.\S+/gi, "ankita-auth.[REDACTED]")
    .replace(/rediss?:\/\/\S+/gi, "[REDACTED_REDIS_URL]")
    .slice(0, 180);
}

async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number,
  fetchImpl: typeof fetch
): Promise<{ response: Response; text: string }> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetchImpl(url, {
      ...init,
      redirect: "manual",
      signal: controller.signal,
    });
    const text = await response.text();
    return { response, text };
  } finally {
    clearTimeout(timer);
  }
}

function buildBaseHeaders(origin?: string, appCheckToken?: string): Record<string, string> {
  const headers: Record<string, string> = {};
  if (origin) headers["Origin"] = origin;
  if (appCheckToken) headers["X-Firebase-AppCheck"] = appCheckToken;
  return headers;
}

function checkWsHandshake(params: {
  wsUrl: string;
  protocols?: string[];
  headers?: Record<string, string>;
  timeoutMs: number;
}): Promise<{ opened: boolean; httpStatus?: number; error?: string }> {
  return new Promise((resolve) => {
    let settled = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let ws: WebSocket | null = null;

    const finish = (outcome: { opened: boolean; httpStatus?: number; error?: string }) => {
      if (settled) return;
      settled = true;
      if (timer) clearTimeout(timer);
      if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
        try {
          ws.close(1000, "smoke-test-complete");
        } catch {
          try {
            ws.terminate();
          } catch {
            // ignore
          }
        }
      }
      resolve(outcome);
    };

    try {
      ws = new WebSocket(params.wsUrl, params.protocols, {
        headers: params.headers,
        handshakeTimeout: params.timeoutMs,
      });
    } catch (err) {
      finish({ opened: false, error: sanitizeErrorMessage(err) });
      return;
    }

    timer = setTimeout(() => {
      finish({ opened: false, error: "WebSocket handshake timed out" });
    }, params.timeoutMs);

    ws.on("open", () => {
      finish({ opened: true });
    });

    ws.on("unexpected-response", (_req, res) => {
      res.resume();
      finish({ opened: false, httpStatus: res.statusCode ?? undefined });
    });

    ws.on("error", (err) => {
      finish({ opened: false, error: sanitizeErrorMessage(err) });
    });
  });
}

async function runCheck(
  name: string,
  fn: () => Promise<{ status: CheckStatus; detail: string }>
): Promise<SmokeCheckResult> {
  const startedAt = Date.now();
  try {
    const out = await fn();
    return { name, status: out.status, detail: out.detail, durationMs: Date.now() - startedAt };
  } catch (err) {
    return {
      name,
      status: "fail",
      detail: sanitizeErrorMessage(err),
      durationMs: Date.now() - startedAt,
    };
  }
}

export async function runSmokeTests(options: SmokeTestOptions): Promise<SmokeTestSummary> {
  const validated = validateBaseUrl(options.baseUrl);
  if (!validated.ok) {
    throw new Error(validated.error);
  }
  const baseUrl = validated.url;
  const timeoutMs = clampTimeoutMs(options.timeoutMs);
  const fetchImpl = options.fetchImpl ?? fetch;
  const expectAuthRequired = Boolean(options.expectAuthRequired);
  const authToken = (options.sessionToken || options.idToken || "").trim();
  const appCheckToken = (options.appCheckToken || "").trim();
  const origin = options.origin?.trim() || undefined;
  const wsLiveUrl = buildWebSocketUrl(baseUrl, "/api/live");

  const results: SmokeCheckResult[] = [];

  // 1. /api/health
  results.push(
    await runCheck("GET /api/health", async () => {
      const { response, text } = await fetchWithTimeout(
        `${baseUrl}/api/health`,
        { method: "GET", headers: buildBaseHeaders(origin) },
        timeoutMs,
        fetchImpl
      );
      if (response.status >= 300 && response.status < 400) {
        return {
          status: "fail",
          detail: `Unexpected HTTP ${response.status} redirect (may indicate auth proxy/cookie wall).`,
        };
      }
      if (response.status !== 200) {
        return { status: "fail", detail: `Expected HTTP 200, received HTTP ${response.status}.` };
      }
      let data: Record<string, unknown>;
      try {
        data = JSON.parse(text) as Record<string, unknown>;
      } catch {
        return { status: "fail", detail: "Response body was not valid JSON." };
      }
      if (data.ok !== true) {
        return { status: "fail", detail: "Response JSON did not return ok=true." };
      }
      const leaks = scanForSecretLeaks(text);
      if (leaks.length > 0) {
        return { status: "fail", detail: `Potential secret pattern detected: ${leaks.join(", ")}.` };
      }
      const configuredCount =
        typeof data.configuredCount === "number" ? data.configuredCount : "unknown";
      const operationalCount =
        typeof data.operationalCount === "number" ? data.operationalCount : "unknown";
      return {
        status: "pass",
        detail: `HTTP 200 ok=true (configured=${configuredCount}, operational=${operationalCount}).`,
      };
    })
  );

  // 2. /api/providers/status (masked metadata only; verify zero secret leaks)
  results.push(
    await runCheck("GET /api/providers/status (secret-free)", async () => {
      const { response, text } = await fetchWithTimeout(
        `${baseUrl}/api/providers/status`,
        { method: "GET", headers: buildBaseHeaders(origin) },
        timeoutMs,
        fetchImpl
      );
      if (response.status !== 200) {
        return { status: "fail", detail: `Expected HTTP 200, received HTTP ${response.status}.` };
      }
      const leaks = scanForSecretLeaks(text);
      if (leaks.length > 0) {
        return {
          status: "fail",
          detail: `Secret-leak check failed (${leaks.join(", ")}). Value intentionally omitted.`,
        };
      }
      let data: Record<string, unknown>;
      try {
        data = JSON.parse(text) as Record<string, unknown>;
      } catch {
        return { status: "fail", detail: "Response body was not valid JSON." };
      }
      const providers = Array.isArray(data.providers) ? data.providers.length : "unknown";
      return {
        status: "pass",
        detail: `HTTP 200 valid JSON (providers=${providers}, zero secret patterns detected).`,
      };
    })
  );

  // 3. Protected endpoint unauthenticated behavior (read-only GET /api/voices)
  results.push(
    await runCheck("GET /api/voices (unauthenticated)", async () => {
      const { response } = await fetchWithTimeout(
        `${baseUrl}/api/voices`,
        { method: "GET", headers: buildBaseHeaders(origin) },
        timeoutMs,
        fetchImpl
      );
      if (expectAuthRequired) {
        if (response.status === 401 || response.status === 403 || response.status === 503) {
          return {
            status: "pass",
            detail: `Rejected unauthenticated request with HTTP ${response.status} as required.`,
          };
        }
        return {
          status: "fail",
          detail: `Expected HTTP 401/403/503 with auth required, received HTTP ${response.status}.`,
        };
      }
      if (response.status === 200) {
        return {
          status: "pass",
          detail: "HTTP 200 (auth currently optional or endpoint accessible).",
        };
      }
      if (response.status === 401 || response.status === 403 || response.status === 503) {
        return {
          status: "pass",
          detail: `HTTP ${response.status} (authentication enforcement appears active).`,
        };
      }
      return { status: "fail", detail: `Unexpected HTTP ${response.status}.` };
    })
  );

  // 4. Protected endpoint rejects malformed Bearer token even in optional mode
  results.push(
    await runCheck("GET /api/voices (malformed Bearer rejected)", async () => {
      const headers = buildBaseHeaders(origin, appCheckToken || undefined);
      headers["Authorization"] = "Bearer malformed.invalid.token";
      const { response } = await fetchWithTimeout(
        `${baseUrl}/api/voices`,
        { method: "GET", headers },
        timeoutMs,
        fetchImpl
      );
      if (response.status === 401 || response.status === 403 || response.status === 503) {
        return {
          status: "pass",
          detail: `Malformed Bearer token rejected with HTTP ${response.status}.`,
        };
      }
      return {
        status: "fail",
        detail: `Expected malformed Bearer rejection (401/403/503), received HTTP ${response.status}.`,
      };
    })
  );

  // 5. Protected endpoint authenticated check (non-destructive GET)
  results.push(
    await runCheck("GET /api/voices (authenticated)", async () => {
      if (!authToken) {
        return {
          status: "skip",
          detail: "Set SMOKE_TEST_SESSION_TOKEN or SMOKE_TEST_ID_TOKEN to run authenticated check.",
        };
      }
      const headers = buildBaseHeaders(origin, appCheckToken || undefined);
      headers["Authorization"] = `Bearer ${authToken}`;
      const { response, text } = await fetchWithTimeout(
        `${baseUrl}/api/voices`,
        { method: "GET", headers },
        timeoutMs,
        fetchImpl
      );
      if (response.status !== 200) {
        return { status: "fail", detail: `Expected HTTP 200, received HTTP ${response.status}.` };
      }
      let data: Record<string, unknown>;
      try {
        data = JSON.parse(text) as Record<string, unknown>;
      } catch {
        return { status: "fail", detail: "Response body was not valid JSON." };
      }
      const voiceCount = Array.isArray(data.voices) ? data.voices.length : 0;
      return {
        status: "pass",
        detail: `HTTP 200 authenticated response (voices=${voiceCount}).`,
      };
    })
  );

  // 6. WebSocket /api/live rejects malformed subprotocol token (never uses query string)
  results.push(
    await runCheck("WS /api/live (malformed token rejected)", async () => {
      const res = await checkWsHandshake({
        wsUrl: wsLiveUrl,
        protocols: [`${WS_AUTH_PROTOCOL_PREFIX}malformed.invalid`],
        headers: buildBaseHeaders(origin, appCheckToken || undefined),
        timeoutMs,
      });
      if (!res.opened && (res.httpStatus === 401 || res.httpStatus === 403 || res.httpStatus === 503)) {
        return {
          status: "pass",
          detail: `Malformed WebSocket token rejected with HTTP ${res.httpStatus}.`,
        };
      }
      if (res.opened) {
        return {
          status: "fail",
          detail: "WebSocket unexpectedly accepted a malformed auth token.",
        };
      }
      return {
        status: "fail",
        detail: res.httpStatus
          ? `Expected HTTP 401/403/503 rejection, received HTTP ${res.httpStatus}.`
          : `Connection failed before auth rejection: ${res.error || "unknown error"}.`,
      };
    })
  );

  // 7. WebSocket /api/live unauthenticated handshake behavior (immediately closed if opened)
  results.push(
    await runCheck("WS /api/live (unauthenticated)", async () => {
      const res = await checkWsHandshake({
        wsUrl: wsLiveUrl,
        headers: buildBaseHeaders(origin),
        timeoutMs,
      });
      if (expectAuthRequired) {
        if (!res.opened && (res.httpStatus === 401 || res.httpStatus === 403 || res.httpStatus === 503)) {
          return {
            status: "pass",
            detail: `Rejected unauthenticated WebSocket upgrade with HTTP ${res.httpStatus}.`,
          };
        }
        return {
          status: "fail",
          detail: res.opened
            ? "WebSocket allowed unauthenticated upgrade despite SMOKE_TEST_EXPECT_AUTH_REQUIRED=true."
            : `Expected HTTP 401/403/503, got ${res.httpStatus ?? res.error ?? "unknown"}.`,
        };
      }
      if (res.opened) {
        return {
          status: "pass",
          detail: "WebSocket upgraded cleanly and closed without sending messages (auth optional).",
        };
      }
      if (res.httpStatus === 401 || res.httpStatus === 403 || res.httpStatus === 503) {
        return {
          status: "pass",
          detail: `WebSocket rejected unauthenticated upgrade with HTTP ${res.httpStatus} (auth enforced).`,
        };
      }
      return {
        status: "fail",
        detail: res.httpStatus
          ? `Unexpected WebSocket upgrade HTTP ${res.httpStatus}.`
          : `WebSocket handshake failed: ${res.error || "unknown error"}.`,
      };
    })
  );

  // 8. WebSocket /api/live authenticated handshake check (immediately closed, no messages sent)
  results.push(
    await runCheck("WS /api/live (authenticated)", async () => {
      if (!authToken) {
        return {
          status: "skip",
          detail: "Set SMOKE_TEST_SESSION_TOKEN or SMOKE_TEST_ID_TOKEN to run authenticated WS check.",
        };
      }
      const res = await checkWsHandshake({
        wsUrl: wsLiveUrl,
        protocols: [`${WS_AUTH_PROTOCOL_PREFIX}${authToken}`],
        headers: buildBaseHeaders(origin, appCheckToken || undefined),
        timeoutMs,
      });
      if (res.opened) {
        return {
          status: "pass",
          detail: "Authenticated WebSocket upgraded cleanly via subprotocol and closed without messages.",
        };
      }
      return {
        status: "fail",
        detail: res.httpStatus
          ? `Authenticated WebSocket upgrade rejected with HTTP ${res.httpStatus}.`
          : `Authenticated WebSocket handshake failed: ${res.error || "unknown error"}.`,
      };
    })
  );

  const passed = results.filter((r) => r.status === "pass").length;
  const failed = results.filter((r) => r.status === "fail").length;
  const skipped = results.filter((r) => r.status === "skip").length;

  return { baseUrl, results, passed, failed, skipped };
}

function parseCliArgs(argv: string[]): { help?: boolean; url?: string; error?: string } {
  let url: string | undefined;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--help" || arg === "-h") return { help: true };
    if (arg === "--url") {
      if (i + 1 >= argv.length) return { error: "Missing value after --url." };
      url = argv[i + 1];
      i += 1;
      continue;
    }
    if (arg.startsWith("--url=")) {
      url = arg.slice("--url=".length);
      continue;
    }
    if (arg.startsWith("-")) {
      return { error: `Unknown flag: ${arg}. Pass credentials via environment variables only.` };
    }
    if (!url) {
      url = arg;
      continue;
    }
    return { error: `Unexpected extra argument: ${arg}.` };
  }
  return { url };
}

function printUsage(): void {
  console.log("Usage:");
  console.log("  node scripts/smoke-test.ts --url https://your-cloud-run-service.run.app");
  console.log("  SMOKE_TEST_URL=https://your-cloud-run-service.run.app node scripts/smoke-test.ts");
  console.log("");
  console.log("Optional environment variables (never printed):");
  console.log("  SMOKE_TEST_ID_TOKEN              Firebase ID token");
  console.log("  SMOKE_TEST_SESSION_TOKEN         Backend HMAC session token");
  console.log("  SMOKE_TEST_APP_CHECK_TOKEN       Firebase App Check token");
  console.log("  SMOKE_TEST_EXPECT_AUTH_REQUIRED  'true' to assert unauthenticated calls fail");
  console.log("  SMOKE_TEST_TIMEOUT_MS            Timeout per check (default 10000)");
  console.log("  SMOKE_TEST_ORIGIN                Optional Origin header");
}

function isMainModule(): boolean {
  const entry = process.argv[1];
  if (!entry) return false;
  return import.meta.url === pathToFileURL(path.resolve(entry)).href;
}

if (isMainModule()) {
  void (async () => {
    const parsed = parseCliArgs(process.argv.slice(2));
    if (parsed.help) {
      printUsage();
      process.exit(0);
    }
    if (parsed.error) {
      console.error(`ERROR: ${parsed.error}`);
      process.exit(1);
    }
    const rawUrl = parsed.url || process.env.SMOKE_TEST_URL || process.env.BACKEND_URL || "";
    const validated = validateBaseUrl(rawUrl);
    if (!validated.ok) {
      console.error(`ERROR: ${validated.error}`);
      printUsage();
      process.exit(1);
    }

    const summary = await runSmokeTests({
      baseUrl: validated.url,
      timeoutMs: clampTimeoutMs(process.env.SMOKE_TEST_TIMEOUT_MS),
      expectAuthRequired: process.env.SMOKE_TEST_EXPECT_AUTH_REQUIRED === "true",
      idToken: process.env.SMOKE_TEST_ID_TOKEN,
      sessionToken: process.env.SMOKE_TEST_SESSION_TOKEN,
      appCheckToken: process.env.SMOKE_TEST_APP_CHECK_TOKEN,
      origin: process.env.SMOKE_TEST_ORIGIN,
    });

    console.log(`ANKITA Student AI smoke tests against ${summary.baseUrl}`);
    for (const item of summary.results) {
      const label = item.status.toUpperCase().padEnd(4);
      console.log(`[${label}] ${item.name} (${item.durationMs}ms) - ${item.detail}`);
    }
    console.log(
      `Summary: ${summary.passed} passed, ${summary.failed} failed, ${summary.skipped} skipped`
    );
    process.exit(summary.failed > 0 ? 1 : 0);
  })();
}
