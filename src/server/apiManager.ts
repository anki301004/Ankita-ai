import crypto from "crypto";
import fs from "fs";
import path from "path";

// ============================================================================
// ANKITA AI — ZERO-COST CENTRAL MULTI-API MANAGER & ENCRYPTED SECRET VAULT
// Strict free-only enforcement (by default), automatic failover, multi-key
// safe rotation, per-model cooldown, all 8 provider templates, encrypted
// AES-256-GCM server-side storage, redacted logging, and admin protection.
// ============================================================================

export const ZERO_COST_POLICY = Object.freeze({
  FREE_ONLY: true,
  PAID_API_ENABLED: false,
  AUTO_BILLING: false,
  AUTO_CREDIT_PURCHASE: false,
} as const);

export interface RuntimePolicy {
  FREE_ONLY: boolean;
  PAID_API_ENABLED: boolean;
  AUTO_BILLING: false;
  AUTO_CREDIT_PURCHASE: false;
  policyUpdatedAt: string | null;
  policyUpdatedReason: string | null;
}

export type BuiltinProviderId = "gemini" | "groq" | "openrouter" | "cloudflare";
export type ProviderTemplateId =
  | "gemini"
  | "groq"
  | "openrouter"
  | "cloudflare"
  | "openai"
  | "anthropic"
  | "mistral"
  | "custom";

export type ProviderProtocol = "gemini" | "openai_compatible" | "anthropic";
export type ProviderCostClass = "free_only" | "paid" | "unverified";
export type ProviderId = BuiltinProviderId | (string & {});
export type TaskType = "chat" | "research" | "voice_search" | "summary" | "vision" | "document" | "test";
export type ProviderStatus =
  | "operational"
  | "cooling_down"
  | "auth_error"
  | "disabled"
  | "unconfigured"
  | "paid_blocked"
  | "error"
  | "unverified";

export type ErrorKind =
  | "rate_limit"
  | "quota_exhausted"
  | "auth_invalid"
  | "permission_denied"
  | "billing_required"
  | "model_unavailable"
  | "timeout"
  | "server_transient"
  | "network"
  | "partial_stream"
  | "unknown";

export interface NormalizedMessage {
  role: "system" | "user" | "assistant";
  content: string;
}

export interface ModelEligibility {
  model: string;
  verifiedFree: boolean;
  classification: "free_verified" | "paid_blocked" | "unverified";
  reason: string;
  supportsStreaming: boolean;
  supportsMultimodal?: boolean;
  supportsTools?: boolean;
}

export interface ProviderTemplate {
  id: ProviderTemplateId;
  name: string;
  protocol: ProviderProtocol;
  defaultEndpoint: string;
  defaultModel: string;
  suggestedModels: string[];
  costClassification: ProviderCostClass;
  needsAccountId: boolean;
  supportsMultimodal: boolean;
  supportsTools: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
}

export const PROVIDER_CATALOG: readonly ProviderTemplate[] = Object.freeze([
  {
    id: "gemini",
    name: "Google Gemini",
    protocol: "gemini",
    defaultEndpoint: "https://generativelanguage.googleapis.com",
    defaultModel: "gemini-3.5-flash-lite",
    suggestedModels: ["gemini-3.5-flash-lite", "gemini-helium"],
    costClassification: "free_only",
    needsAccountId: false,
    supportsMultimodal: true,
    supportsTools: true,
    freeAllowanceNote: "Free tier: gemini-3.5-flash-lite primary + gemini-helium (20 req/day) fallback",
    privacyNote: "Google AI Studio Free Tier policy applies.",
  },
  {
    id: "groq",
    name: "Groq Cloud",
    protocol: "openai_compatible",
    defaultEndpoint: "https://api.groq.com/openai/v1/chat/completions",
    defaultModel: "llama-3.3-70b-versatile",
    suggestedModels: [
      "openai/gpt-oss-120b",
      "llama-3.3-70b-versatile",
      "openai/gpt-oss-20b",
      "llama-3.1-8b-instant",
      "gemma2-9b-it",
    ],
    costClassification: "free_only",
    needsAccountId: false,
    supportsMultimodal: false,
    supportsTools: true,
    freeAllowanceNote: "Free Developer Tier with per-minute & daily token limits",
    privacyNote: "Zero-retention options depend on your Groq org settings.",
  },
  {
    id: "openrouter",
    name: "OpenRouter Free",
    protocol: "openai_compatible",
    defaultEndpoint: "https://openrouter.ai/api/v1/chat/completions",
    defaultModel: "openrouter/free",
    suggestedModels: [
      "openrouter/free",
      "meta-llama/llama-3.3-70b-instruct:free",
      "google/gemma-3-27b-it:free",
      "qwen/qwen3-coder:free",
      "mistralai/mistral-small-3.1-24b-instruct:free",
      "deepseek/deepseek-r1-0528:free",
    ],
    costClassification: "free_only",
    needsAccountId: false,
    supportsMultimodal: false,
    supportsTools: true,
    freeAllowanceNote: "Free-only (:free) models strictly enforced while FREE_ONLY is enabled",
    privacyNote: "Free model providers may log prompts per OpenRouter policy.",
  },
  {
    id: "cloudflare",
    name: "Cloudflare Workers AI",
    protocol: "openai_compatible",
    defaultEndpoint:
      "https://api.cloudflare.com/client/v4/accounts/{ACCOUNT_ID}/ai/v1/chat/completions",
    defaultModel: "@cf/meta/llama-3.1-8b-instruct",
    suggestedModels: [
      "@cf/zai-org/glm-4.7-flash",
      "@cf/meta/llama-3.1-8b-instruct",
      "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
      "@cf/meta/llama-3.2-3b-instruct",
      "@cf/qwen/qwen2.5-7b-instruct",
    ],
    costClassification: "free_only",
    needsAccountId: true,
    supportsMultimodal: false,
    supportsTools: false,
    freeAllowanceNote: "Free tier: 10,000 Neurons/day across Workers AI models",
    privacyNote: "Runs on Cloudflare global edge; no prompt training by default.",
  },
  {
    id: "openai",
    name: "OpenAI",
    protocol: "openai_compatible",
    defaultEndpoint: "https://api.openai.com/v1/chat/completions",
    defaultModel: "gpt-4o-mini",
    suggestedModels: ["gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"],
    costClassification: "paid",
    needsAccountId: false,
    supportsMultimodal: true,
    supportsTools: true,
    freeAllowanceNote: "Paid API (blocked while FREE_ONLY mode is enabled).",
    privacyNote: "OpenAI API data policy applies.",
  },
  {
    id: "anthropic",
    name: "Anthropic Claude",
    protocol: "anthropic",
    defaultEndpoint: "https://api.anthropic.com/v1/messages",
    defaultModel: "claude-3-5-haiku-latest",
    suggestedModels: ["claude-3-5-haiku-latest", "claude-sonnet-4-20250514"],
    costClassification: "paid",
    needsAccountId: false,
    supportsMultimodal: true,
    supportsTools: true,
    freeAllowanceNote: "Paid API (blocked while FREE_ONLY mode is enabled).",
    privacyNote: "Anthropic commercial API data policy applies.",
  },
  {
    id: "mistral",
    name: "Mistral AI",
    protocol: "openai_compatible",
    defaultEndpoint: "https://api.mistral.ai/v1/chat/completions",
    defaultModel: "mistral-small-latest",
    suggestedModels: ["mistral-small-latest", "open-mistral-nemo", "mistral-large-latest"],
    costClassification: "paid",
    needsAccountId: false,
    supportsMultimodal: false,
    supportsTools: true,
    freeAllowanceNote:
      "Classified as paid by default; confirm your Experiment free-tier eligibility before enabling under FREE_ONLY.",
    privacyNote: "Mistral La Plateforme policy applies (free tier may train on inputs).",
  },
  {
    id: "custom",
    name: "Other Compatible API",
    protocol: "openai_compatible",
    defaultEndpoint: "https://",
    defaultModel: "",
    suggestedModels: [],
    costClassification: "unverified",
    needsAccountId: false,
    supportsMultimodal: false,
    supportsTools: false,
    freeAllowanceNote: "OpenAI-compatible public HTTPS endpoint (verify free tier before enabling).",
    privacyNote: "Custom external provider — review its privacy policy before sending sensitive data.",
  },
]);

export interface ProviderQuotaStats {
  dayKey: string;
  monthKey: string;
  dailyRequests: number;
  monthlyRequests: number;
  dailyErrors: number;
  dailyRateLimits: number;
  dailyFailoversOut: number;
  totalRequests: number;
  totalSuccesses: number;
  totalFailures: number;
  providerRemainingRequests: number | null;
  providerLimitRequests: number | null;
  providerRemainingTokens: number | null;
  providerResetAt: string | null;
  lastLatencyMs: number | null;
  avgLatencyMs: number | null;
  lastSuccessAt: string | null;
  lastErrorAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
  cooldownUntil: number;
  consecutiveFailures: number;
}

export interface ProviderApiKeyRecord {
  id: string;
  label: string;
  value: string;
  source: "vault" | "runtime";
  enabled: boolean;
  addedAt: string;
  dailyRequests: number;
  dayKey: string;
  totalRequests: number;
  totalErrors: number;
  rateLimitHits: number;
  cooldownUntil: number;
  lastUsedAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
}

export interface PublicKeyView {
  id: string;
  label: string;
  source: "env" | "vault" | "runtime";
  maskedKey: string;
  enabled: boolean;
  editable: boolean;
  status: "ready" | "cooling_down" | "auth_error" | "disabled";
  dailyRequests: number;
  totalRequests: number;
  totalErrors: number;
  rateLimitHits: number;
  cooldownRemainingSec: number;
  lastUsedAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
}

export interface FailoverLogEntry {
  id: string;
  timestamp: string;
  taskType: TaskType;
  fromProvider: string;
  toProvider: string | null;
  model: string;
  errorKind: ErrorKind;
  httpStatus: number | null;
  reason: string;
  recovered: boolean;
}

export interface ProviderRecord {
  id: string;
  templateId: ProviderTemplateId;
  name: string;
  kind: ProviderProtocol;
  builtin: boolean;
  enabled: boolean;
  priority: number;
  endpoint: string;
  model: string;
  fallbackModels: string[];
  availableFreeModels: string[];
  costClassification: ProviderCostClass;
  apiKeyEnvVar: string;
  accountIdEnvVar?: string;
  keys: ProviderApiKeyRecord[];
  rotationCursor: number;
  runtimeAccountId?: string;
  extraHeaders?: Record<string, string>;
  supportsMultimodal: boolean;
  supportsTools: boolean;
  supportsStreaming: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
  verifiedModels: Map<string, ModelEligibility>;
  modelCooldownUntil: Map<string, number>;
  envKeyCooldownUntil: number;
  envKeyStats: {
    dayKey: string;
    dailyRequests: number;
    totalRequests: number;
    totalErrors: number;
    rateLimitHits: number;
    lastUsedAt: string | null;
    lastErrorCode: string | null;
    lastErrorMessage: string | null;
  };
  status: ProviderStatus;
  lastTestedAt: string | null;
  lastTestResult: { ok: boolean; latencyMs: number | null; message: string; at: string } | null;
  stats: ProviderQuotaStats;
}

export interface PublicProviderView {
  id: string;
  templateId: ProviderTemplateId;
  name: string;
  kind: ProviderProtocol;
  builtin: boolean;
  enabled: boolean;
  priority: number;
  endpoint: string;
  model: string;
  fallbackModels: string[];
  modelClassification: ModelEligibility["classification"];
  modelVerificationReason: string;
  availableFreeModels: string[];
  classification: ProviderCostClass;
  configured: boolean;
  credentialSource: "env" | "vault" | "runtime" | "none";
  maskedKey: string;
  keyCount: number;
  activeKeyCount: number;
  keys: PublicKeyView[];
  maskedAccountId: string | null;
  needsAccountId: boolean;
  status: ProviderStatus;
  supportsMultimodal: boolean;
  supportsTools: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
  lastTestedAt: string | null;
  lastTestResult: { ok: boolean; latencyMs: number | null; message: string; at: string } | null;
  coolingModels: Array<{ model: string; remainingSec: number }>;
  stats: Omit<ProviderQuotaStats, "cooldownUntil"> & {
    cooldownUntilIso: string | null;
    cooldownRemainingSec: number;
  };
}

export interface StreamExecutionRequest {
  taskType: TaskType;
  messages: NormalizedMessage[];
  systemInstruction: string;
  hasMultimodal?: boolean;
  temperature?: number;
  maxTokens?: number;
  signal: AbortSignal;
  onDelta: (text: string) => void;
  onProviderSelected?: (info: { id: string; name: string; model: string; attempt: number }) => void;
  onFailover?: (entry: FailoverLogEntry) => void;
  geminiExecutor?: (opts: {
    model: string;
    apiKey: string;
    keyId: string;
    signal: AbortSignal;
    onDelta: (text: string) => void;
    onRateLimitHeaders?: (headers: Headers | Record<string, string>) => void;
  }) => Promise<{ emittedAny: boolean; sources?: Array<{ url: string; title?: string }> }>;
}

export interface StreamExecutionResult {
  ok: boolean;
  providerId: string | null;
  providerName: string | null;
  model: string | null;
  sources?: Array<{ url: string; title?: string }>;
  latencyMs: number;
  attempts: number;
  failoverEvents: FailoverLogEntry[];
  error?: { kind: ErrorKind; status: number; message: string };
}

export interface TextExecutionRequest {
  taskType: TaskType;
  messages: NormalizedMessage[];
  systemInstruction: string;
  hasMultimodal?: boolean;
  temperature?: number;
  maxTokens?: number;
  signal?: AbortSignal;
  geminiExecutor?: (opts: { model: string; apiKey: string; keyId: string }) => Promise<{
    text: string;
    sources?: Array<{ url: string; title?: string }>;
  }>;
}

export interface TextExecutionResult {
  ok: boolean;
  text: string;
  providerId: string | null;
  providerName: string | null;
  model: string | null;
  sources?: Array<{ url: string; title?: string }>;
  latencyMs: number;
  attempts: number;
  error?: { kind: ErrorKind; status: number; message: string };
}

// ---------------------------------------------------------------------------
// Verified Free Model Allowlists & Paid Model Blocklists
// ---------------------------------------------------------------------------
const VERIFIED_FREE_MODELS: Record<string, string[]> = {
  gemini: ["gemini-3.5-flash-lite", "gemini-helium"],
  groq: [
    "openai/gpt-oss-120b",
    "llama-3.3-70b-versatile",
    "openai/gpt-oss-20b",
    "llama-3.1-8b-instant",
    "gemma2-9b-it",
  ],
  openrouter: [
    "openrouter/free",
    "meta-llama/llama-3.3-70b-instruct:free",
    "google/gemma-3-27b-it:free",
    "qwen/qwen3-coder:free",
    "mistralai/mistral-small-3.1-24b-instruct:free",
    "deepseek/deepseek-r1-0528:free",
  ],
  cloudflare: [
    "@cf/zai-org/glm-4.7-flash",
    "@cf/meta/llama-3.1-8b-instruct",
    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
    "@cf/meta/llama-3.2-3b-instruct",
    "@cf/qwen/qwen2.5-7b-instruct",
  ],
};

const KNOWN_PAID_PATTERNS: RegExp[] = [
  /^gpt-4/i,
  /^gpt-5/i,
  /^o1(-|$)/i,
  /^o3(-|$)/i,
  /^o4(-|$)/i,
  /claude-/i,
  /gemini-3\.1-flash-lite-image/i,
  /gemini-3-pro-image/i,
  /gemini-nano-banana/i,
  /gemini-.*-pro-paid/i,
  /^openai\/gpt-4/i,
  /^anthropic\//i,
  /:beta-paid/i,
];

// ---------------------------------------------------------------------------
// Encrypted Server-Side Vault Helpers (AES-256-GCM)
// ---------------------------------------------------------------------------
interface EncryptedBlob {
  iv: string;
  tag: string;
  data: string;
}

interface PersistedVaultKey {
  id: string;
  label: string;
  enabled: boolean;
  addedAt: string;
  secret: EncryptedBlob;
}

interface PersistedVaultProvider {
  id: string;
  templateId: ProviderTemplateId;
  name: string;
  kind: ProviderProtocol;
  builtin: boolean;
  enabled: boolean;
  priority: number;
  endpoint: string;
  model: string;
  fallbackModels: string[];
  availableFreeModels: string[];
  costClassification: ProviderCostClass;
  apiKeyEnvVar: string;
  accountIdEnvVar?: string;
  supportsMultimodal: boolean;
  supportsTools: boolean;
  supportsStreaming: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
  verifiedModels: Array<[string, ModelEligibility]>;
  keys: PersistedVaultKey[];
  accountId?: EncryptedBlob;
}

interface PersistedVaultFile {
  version: 1;
  updatedAt: string;
  policy: RuntimePolicy;
  claimedAdminHash: string | null;
  providers: PersistedVaultProvider[];
}

function encryptSecret(plain: string, masterKey: Buffer): EncryptedBlob {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv("aes-256-gcm", masterKey, iv);
  const encrypted = Buffer.concat([cipher.update(plain, "utf8"), cipher.final()]);
  const tag = cipher.getAuthTag();
  return {
    iv: iv.toString("base64"),
    tag: tag.toString("base64"),
    data: encrypted.toString("base64"),
  };
}

function decryptSecret(blob: EncryptedBlob, masterKey: Buffer): string {
  const decipher = crypto.createDecipheriv(
    "aes-256-gcm",
    masterKey,
    Buffer.from(blob.iv, "base64")
  );
  decipher.setAuthTag(Buffer.from(blob.tag, "base64"));
  const plain = Buffer.concat([
    decipher.update(Buffer.from(blob.data, "base64")),
    decipher.final(),
  ]);
  return plain.toString("utf8");
}

function loadOrCreateMasterKey(vaultDir: string, env: Record<string, string | undefined>): Buffer {
  const envKey = env.ANKITA_SECRETS_KEY?.trim();
  if (envKey) {
    return crypto.createHash("sha256").update(envKey).digest();
  }
  fs.mkdirSync(vaultDir, { recursive: true, mode: 0o700 });
  const keyFile = path.join(vaultDir, ".master.key");
  if (fs.existsSync(keyFile)) {
    const raw = fs.readFileSync(keyFile, "utf8").trim();
    const buf = Buffer.from(raw, "base64");
    if (buf.length === 32) return buf;
  }
  const generated = crypto.randomBytes(32);
  fs.writeFileSync(keyFile, generated.toString("base64"), { mode: 0o600 });
  return generated;
}

// ---------------------------------------------------------------------------
// Security Helpers: Redaction, Masking, SSRF Validation
// ---------------------------------------------------------------------------
export function redactSecrets(input: string, knownSecrets: string[] = []): string {
  let out = String(input || "")
    .replace(/AIza[0-9A-Za-z\-_]{20,}/g, "[REDACTED_GEMINI_KEY]")
    .replace(/gsk_[0-9A-Za-z\-_]{16,}/g, "[REDACTED_GROQ_KEY]")
    .replace(/sk-or-v1-[0-9A-Za-z\-_]{16,}/g, "[REDACTED_OPENROUTER_KEY]")
    .replace(/sk-ant-[0-9A-Za-z\-_]{16,}/g, "[REDACTED_ANTHROPIC_KEY]")
    .replace(/sk-proj-[0-9A-Za-z\-_]{16,}/g, "[REDACTED_OPENAI_KEY]")
    .replace(/sk-[0-9A-Za-z\-_]{20,}/g, "[REDACTED_KEY]")
    .replace(/cfut_[0-9A-Za-z\-_]{16,}/g, "[REDACTED_CF_TOKEN]")
    .replace(/ghp_[0-9A-Za-z]{20,}/g, "[REDACTED_GITHUB_TOKEN]")
    .replace(/github_pat_[0-9A-Za-z_]{20,}/g, "[REDACTED_GITHUB_TOKEN]")
    .replace(/rediss?:\/\/[^\s"'<>]+/gi, "redis://[REDACTED_CREDENTIALS]")
    .replace(/"private_key"\s*:\s*"[^"]+"/gi, '"private_key":"[REDACTED]"')
    .replace(/Bearer\s+[0-9A-Za-z\-_\.]{12,}/gi, "Bearer [REDACTED_TOKEN]")
    .replace(/Basic\s+[0-9A-Za-z+/=]{8,}/gi, "Basic [REDACTED_CREDENTIALS]")
    .replace(
      /([?&](?:key|api[_-]?key|token|access[_-]?token|passcode|password)=)[^&#\s]+/gi,
      "$1[REDACTED]"
    )
    .replace(
      /(api[_-]?key|token|secret|passcode|password|authorization|proxy-authorization|x-api-key|x-goog-api-key|cf-auth-key|cookie|set-cookie)\s*[:=]\s*["']?[^\s"',;}]+/gi,
      "$1=[REDACTED]"
    );
  for (const s of knownSecrets) {
    if (s && s.length >= 6 && out.includes(s)) {
      out = out.split(s).join("[REDACTED_SECRET]");
    }
  }
  return out.slice(0, 320);
}

export function maskSecret(value: string | undefined | null): string {
  const clean = (value || "").trim();
  if (!clean) return "";
  if (clean.length <= 6) return "••••••";
  return `${clean.slice(0, 4)}••••••${clean.slice(-4)}`;
}

export function isValidPublicHttpsEndpoint(raw: string): URL | null {
  try {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    // Allow {ACCOUNT_ID} placeholder for Cloudflare Workers AI URL templates
    const forCheck = trimmed.replace("{ACCOUNT_ID}", "account-placeholder");
    const u = new URL(forCheck);
    if (u.protocol !== "https:") return null;
    const host = u.hostname.toLowerCase();
    if (
      !host ||
      host === "localhost" ||
      host.endsWith(".local") ||
      host.endsWith(".internal") ||
      host === "0.0.0.0" ||
      host === "::1" ||
      host.startsWith("[")
    ) {
      return null;
    }
    const ipv4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (ipv4) {
      const [a, b] = [Number(ipv4[1]), Number(ipv4[2])];
      if (
        a === 10 ||
        a === 127 ||
        a === 0 ||
        (a === 169 && b === 254) ||
        (a === 172 && b >= 16 && b <= 31) ||
        (a === 192 && b === 168)
      ) {
        return null;
      }
    }
    return new URL(trimmed.includes("{ACCOUNT_ID}") ? forCheck : trimmed);
  } catch {
    return null;
  }
}

function getDayKey(now = Date.now()): string {
  return new Date(now).toISOString().slice(0, 10);
}

function getMonthKey(now = Date.now()): string {
  return new Date(now).toISOString().slice(0, 7);
}

function createEmptyStats(now = Date.now()): ProviderQuotaStats {
  return {
    dayKey: getDayKey(now),
    monthKey: getMonthKey(now),
    dailyRequests: 0,
    monthlyRequests: 0,
    dailyErrors: 0,
    dailyRateLimits: 0,
    dailyFailoversOut: 0,
    totalRequests: 0,
    totalSuccesses: 0,
    totalFailures: 0,
    providerRemainingRequests: null,
    providerLimitRequests: null,
    providerRemainingTokens: null,
    providerResetAt: null,
    lastLatencyMs: null,
    avgLatencyMs: null,
    lastSuccessAt: null,
    lastErrorAt: null,
    lastErrorCode: null,
    lastErrorMessage: null,
    cooldownUntil: 0,
    consecutiveFailures: 0,
  };
}

function createEmptyEnvKeyStats(now = Date.now()) {
  return {
    dayKey: getDayKey(now),
    dailyRequests: 0,
    totalRequests: 0,
    totalErrors: 0,
    rateLimitHits: 0,
    lastUsedAt: null as string | null,
    lastErrorCode: null as string | null,
    lastErrorMessage: null as string | null,
  };
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    if (signal?.aborted) return resolve();
    const timer = setTimeout(resolve, ms);
    signal?.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        resolve();
      },
      { once: true }
    );
  });
}

// ---------------------------------------------------------------------------
// Error Classification & Retry-After Parsing
// ---------------------------------------------------------------------------
export interface ClassifiedError {
  kind: ErrorKind;
  httpStatus: number | null;
  retryAfterMs: number | null;
  shouldRetryTransient: boolean;
  shouldFailover: boolean;
  cooldownMs: number;
  message: string;
}

export function parseRetryAfterMs(headerVal: string | null | undefined): number | null {
  if (!headerVal) return null;
  const trimmed = headerVal.trim();
  const secs = Number(trimmed);
  if (Number.isFinite(secs) && secs >= 0) {
    return Math.min(secs * 1000, 60 * 60 * 1000);
  }
  const dateMs = Date.parse(trimmed);
  if (Number.isFinite(dateMs)) {
    const delta = dateMs - Date.now();
    return delta > 0 ? Math.min(delta, 60 * 60 * 1000) : 0;
  }
  return null;
}

export function classifyProviderError(err: unknown, knownSecrets: string[] = []): ClassifiedError {
  const errObj = err as {
    status?: number;
    httpStatus?: number;
    code?: string;
    name?: string;
    message?: string;
    retryAfterMs?: number | null;
    partialStreamed?: boolean;
  } | null;

  const rawMsg = redactSecrets(
    err instanceof Error ? err.message : typeof errObj?.message === "string" ? errObj.message : String(err),
    knownSecrets
  );
  const lower = rawMsg.toLowerCase();

  let httpStatus: number | null =
    typeof errObj?.httpStatus === "number"
      ? errObj.httpStatus
      : typeof errObj?.status === "number"
      ? errObj.status
      : null;

  if (!httpStatus) {
    const m = rawMsg.match(/\bHTTP\s+(\d{3})\b/i) || rawMsg.match(/\b(401|402|403|404|408|429|500|502|503|504)\b/);
    if (m) httpStatus = Number(m[1]);
  }

  const retryAfterMs = typeof errObj?.retryAfterMs === "number" ? errObj.retryAfterMs : null;

  if (errObj?.partialStreamed) {
    return {
      kind: "partial_stream",
      httpStatus,
      retryAfterMs,
      shouldRetryTransient: false,
      shouldFailover: false,
      cooldownMs: 0,
      message: rawMsg,
    };
  }

  if (
    httpStatus === 402 ||
    lower.includes("billing") ||
    lower.includes("insufficient_quota") ||
    lower.includes("credit") ||
    lower.includes("payment required") ||
    lower.includes("paid plan")
  ) {
    return {
      kind: "billing_required",
      httpStatus: httpStatus ?? 402,
      retryAfterMs,
      shouldRetryTransient: false,
      shouldFailover: true,
      cooldownMs: 60 * 60 * 1000,
      message: rawMsg,
    };
  }

  if (
    httpStatus === 401 ||
    lower.includes("api_key_invalid") ||
    lower.includes("invalid api key") ||
    lower.includes("invalid_api_key") ||
    lower.includes("unauthorized")
  ) {
    return {
      kind: "auth_invalid",
      httpStatus: httpStatus ?? 401,
      retryAfterMs: null,
      shouldRetryTransient: false,
      shouldFailover: true,
      cooldownMs: 60 * 60 * 1000,
      message: rawMsg,
    };
  }

  if (httpStatus === 403 || lower.includes("permission_denied") || lower.includes("forbidden")) {
    return {
      kind: "permission_denied",
      httpStatus: httpStatus ?? 403,
      retryAfterMs: null,
      shouldRetryTransient: false,
      shouldFailover: true,
      cooldownMs: 30 * 60 * 1000,
      message: rawMsg,
    };
  }

  if (
    httpStatus === 429 ||
    lower.includes("rate limit") ||
    lower.includes("resource_exhausted") ||
    lower.includes("quota") ||
    lower.includes("too many requests")
  ) {
    const isDaily =
      lower.includes("per day") || lower.includes("daily") || /retry in \d+h/i.test(rawMsg);
    return {
      kind: isDaily ? "quota_exhausted" : "rate_limit",
      httpStatus: httpStatus ?? 429,
      retryAfterMs,
      shouldRetryTransient: false,
      shouldFailover: true,
      cooldownMs: retryAfterMs ?? (isDaily ? 10 * 60 * 1000 : 60 * 1000),
      message: rawMsg,
    };
  }

  if (httpStatus === 404 || lower.includes("model_not_found") || lower.includes("not found")) {
    return {
      kind: "model_unavailable",
      httpStatus: httpStatus ?? 404,
      retryAfterMs: null,
      shouldRetryTransient: false,
      shouldFailover: true,
      cooldownMs: 15 * 60 * 1000,
      message: rawMsg,
    };
  }

  if (
    httpStatus === 408 ||
    httpStatus === 504 ||
    errObj?.name === "AbortError" ||
    lower.includes("timeout") ||
    lower.includes("timed out")
  ) {
    return {
      kind: "timeout",
      httpStatus: httpStatus ?? 408,
      retryAfterMs,
      shouldRetryTransient: true,
      shouldFailover: true,
      cooldownMs: 30 * 1000,
      message: rawMsg,
    };
  }

  if (httpStatus === 500 || httpStatus === 502 || httpStatus === 503) {
    return {
      kind: "server_transient",
      httpStatus,
      retryAfterMs,
      shouldRetryTransient: true,
      shouldFailover: true,
      cooldownMs: retryAfterMs ?? 45 * 1000,
      message: rawMsg,
    };
  }

  if (
    lower.includes("econnrefused") ||
    lower.includes("enotfound") ||
    lower.includes("fetch failed") ||
    lower.includes("network")
  ) {
    return {
      kind: "network",
      httpStatus: null,
      retryAfterMs: null,
      shouldRetryTransient: true,
      shouldFailover: true,
      cooldownMs: 45 * 1000,
      message: rawMsg,
    };
  }

  return {
    kind: "unknown",
    httpStatus,
    retryAfterMs: null,
    shouldRetryTransient: false,
    shouldFailover: true,
    cooldownMs: 30 * 1000,
    message: rawMsg,
  };
}

// ---------------------------------------------------------------------------
// Central Free-Only API Manager Class
// ---------------------------------------------------------------------------
export interface ApiManagerOptions {
  env?: Record<string, string | undefined>;
  fetchImpl?: typeof fetch;
  nowImpl?: () => number;
  maxTransientRetries?: number;
  retryBaseDelayMs?: number;
  requestTimeoutMs?: number;
  /** Optional server-side directory for AES-256-GCM encrypted credential vault. */
  vaultDir?: string;
}

export class ZeroCostApiManager {
  public readonly policy = ZERO_COST_POLICY;
  private freeOnly = true;
  private policyUpdatedAt: string | null = null;
  private policyUpdatedReason: string | null = null;

  private providers = new Map<string, ProviderRecord>();
  private failoverLogs: FailoverLogEntry[] = [];
  private activeProviderId: string | null = null;
  private env: Record<string, string | undefined>;
  private fetchImpl: typeof fetch;
  private nowImpl: () => number;
  private maxTransientRetries: number;
  private retryBaseDelayMs: number;
  private requestTimeoutMs: number;

  private vaultDir: string | null = null;
  private vaultFile: string | null = null;
  private masterKey: Buffer | null = null;

  private claimedAdminHash: string | null = null;
  private adminSessions = new Map<string, number>();

  constructor(options: ApiManagerOptions = {}) {
    this.env = options.env ?? process.env;
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch.bind(globalThis);
    this.nowImpl = options.nowImpl ?? (() => Date.now());
    this.maxTransientRetries = options.maxTransientRetries ?? 1;
    this.retryBaseDelayMs = options.retryBaseDelayMs ?? 350;
    this.requestTimeoutMs = options.requestTimeoutMs ?? 25_000;

    if (options.vaultDir) {
      this.vaultDir = path.resolve(options.vaultDir);
      this.vaultFile = path.join(this.vaultDir, "vault.json");
      this.masterKey = loadOrCreateMasterKey(this.vaultDir, this.env);
    }

    this.initBuiltinProviders();
    this.loadVault();
  }

  public getPolicy(): RuntimePolicy {
    return {
      FREE_ONLY: this.freeOnly,
      PAID_API_ENABLED: !this.freeOnly,
      AUTO_BILLING: false,
      AUTO_CREDIT_PURCHASE: false,
      policyUpdatedAt: this.policyUpdatedAt,
      policyUpdatedReason: this.policyUpdatedReason,
    };
  }

  private initBuiltinProviders(): void {
    const appUrl = this.env.APP_URL?.trim() || "https://localhost";
    const builtins: Array<{
      id: BuiltinProviderId;
      template: ProviderTemplate;
      priority: number;
      modelOverride?: string;
      apiKeyEnvVar: string;
      accountIdEnvVar?: string;
      extraHeaders?: Record<string, string>;
      fallbackModels: string[];
    }> = [
      {
        id: "gemini",
        template: PROVIDER_CATALOG[0],
        priority: 1,
        modelOverride: this.env.GEMINI_MODEL?.trim(),
        apiKeyEnvVar: "GEMINI_API_KEY",
        fallbackModels: ["gemini-helium"],
      },
      {
        id: "groq",
        template: PROVIDER_CATALOG[1],
        priority: 2,
        modelOverride: this.env.GROQ_MODEL?.trim(),
        apiKeyEnvVar: "GROQ_API_KEY",
        fallbackModels: ["openai/gpt-oss-20b", "llama-3.1-8b-instant"],
      },
      {
        id: "openrouter",
        template: PROVIDER_CATALOG[2],
        priority: 3,
        modelOverride: this.env.OPENROUTER_MODEL?.trim(),
        apiKeyEnvVar: "OPENROUTER_API_KEY",
        extraHeaders: { "HTTP-Referer": appUrl, "X-Title": "ANKITA AI" },
        fallbackModels: ["meta-llama/llama-3.3-70b-instruct:free", "google/gemma-3-27b-it:free"],
      },
      {
        id: "cloudflare",
        template: PROVIDER_CATALOG[3],
        priority: 4,
        modelOverride: this.env.CLOUDFLARE_MODEL?.trim(),
        apiKeyEnvVar: "CLOUDFLARE_API_TOKEN",
        accountIdEnvVar: "CLOUDFLARE_ACCOUNT_ID",
        fallbackModels: ["@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/meta/llama-3.2-3b-instruct"],
      },
    ];

    for (const b of builtins) {
      const rec: ProviderRecord = {
        id: b.id,
        templateId: b.template.id,
        name: b.template.name,
        kind: b.template.protocol,
        builtin: true,
        enabled: true,
        priority: b.priority,
        endpoint: b.template.defaultEndpoint,
        model: b.modelOverride || b.template.defaultModel,
        fallbackModels: [...b.fallbackModels],
        availableFreeModels: [...b.template.suggestedModels],
        costClassification: b.template.costClassification,
        apiKeyEnvVar: b.apiKeyEnvVar,
        accountIdEnvVar: b.accountIdEnvVar,
        keys: [],
        rotationCursor: 0,
        extraHeaders: b.extraHeaders,
        supportsMultimodal: b.template.supportsMultimodal,
        supportsTools: b.template.supportsTools,
        supportsStreaming: true,
        freeAllowanceNote: b.template.freeAllowanceNote,
        privacyNote: b.template.privacyNote,
        verifiedModels: new Map(),
        modelCooldownUntil: new Map(),
        envKeyCooldownUntil: 0,
        envKeyStats: createEmptyEnvKeyStats(this.nowImpl()),
        status: "unconfigured",
        lastTestedAt: null,
        lastTestResult: null,
        stats: createEmptyStats(this.nowImpl()),
      };
      for (const m of rec.availableFreeModels) {
        rec.verifiedModels.set(m, this.checkModelEligibility(rec, m));
      }
      this.refreshProviderStatus(rec);
      this.providers.set(rec.id, rec);
    }
  }

  // -------------------------------------------------------------------------
  // Encrypted Vault Persistence (Server-Side Only, AES-256-GCM)
  // -------------------------------------------------------------------------
  private loadVault(): void {
    if (!this.vaultFile || !this.masterKey) return;
    if (!fs.existsSync(this.vaultFile)) return;
    try {
      const raw = JSON.parse(fs.readFileSync(this.vaultFile, "utf8")) as PersistedVaultFile;
      if (!raw || raw.version !== 1) return;

      if (typeof raw.policy?.FREE_ONLY === "boolean") {
        this.freeOnly = raw.policy.FREE_ONLY;
        this.policyUpdatedAt = raw.policy.policyUpdatedAt ?? null;
        this.policyUpdatedReason = raw.policy.policyUpdatedReason ?? null;
      }
      // Intentionally ignore any legacy claimedAdminHash from older vault files.
      // Admin authentication requires ANKITA_ADMIN_PASSCODE in server environment.
      this.claimedAdminHash = null;

      for (const sp of raw.providers || []) {
        const decryptedKeys: ProviderApiKeyRecord[] = [];
        for (const k of sp.keys || []) {
          try {
            const plain = decryptSecret(k.secret, this.masterKey);
            if (!plain) continue;
            decryptedKeys.push({
              id: k.id,
              label: k.label,
              value: plain,
              source: "vault",
              enabled: k.enabled !== false,
              addedAt: k.addedAt || new Date(this.nowImpl()).toISOString(),
              dailyRequests: 0,
              dayKey: getDayKey(this.nowImpl()),
              totalRequests: 0,
              totalErrors: 0,
              rateLimitHits: 0,
              cooldownUntil: 0,
              lastUsedAt: null,
              lastErrorCode: null,
              lastErrorMessage: null,
            });
          } catch {
            // Skip unreadable corrupted key entry cleanly
          }
        }
        let decryptedAccount: string | undefined;
        if (sp.accountId) {
          try {
            decryptedAccount = decryptSecret(sp.accountId, this.masterKey) || undefined;
          } catch {
            decryptedAccount = undefined;
          }
        }

        const existing = this.providers.get(sp.id);
        if (existing) {
          existing.name = sp.name || existing.name;
          existing.enabled = typeof sp.enabled === "boolean" ? sp.enabled : existing.enabled;
          existing.priority = typeof sp.priority === "number" ? sp.priority : existing.priority;
          existing.endpoint = sp.endpoint || existing.endpoint;
          existing.model = sp.model || existing.model;
          existing.fallbackModels = Array.isArray(sp.fallbackModels)
            ? sp.fallbackModels
            : existing.fallbackModels;
          existing.availableFreeModels = Array.isArray(sp.availableFreeModels)
            ? sp.availableFreeModels
            : existing.availableFreeModels;
          existing.costClassification = sp.costClassification || existing.costClassification;
          existing.freeAllowanceNote = sp.freeAllowanceNote || existing.freeAllowanceNote;
          existing.keys = decryptedKeys;
          existing.runtimeAccountId = decryptedAccount;
          for (const [m, elig] of sp.verifiedModels || []) {
            existing.verifiedModels.set(m, elig);
          }
          this.refreshProviderStatus(existing);
        } else {
          const rec: ProviderRecord = {
            id: sp.id,
            templateId: sp.templateId || "custom",
            name: sp.name,
            kind: sp.kind || "openai_compatible",
            builtin: false,
            enabled: sp.enabled !== false,
            priority: sp.priority || this.providers.size + 1,
            endpoint: sp.endpoint,
            model: sp.model,
            fallbackModels: Array.isArray(sp.fallbackModels) ? sp.fallbackModels : [],
            availableFreeModels: Array.isArray(sp.availableFreeModels)
              ? sp.availableFreeModels
              : [sp.model],
            costClassification: sp.costClassification || "unverified",
            apiKeyEnvVar: sp.apiKeyEnvVar || "",
            accountIdEnvVar: sp.accountIdEnvVar,
            keys: decryptedKeys,
            rotationCursor: 0,
            runtimeAccountId: decryptedAccount,
            supportsMultimodal: Boolean(sp.supportsMultimodal),
            supportsTools: Boolean(sp.supportsTools),
            supportsStreaming: sp.supportsStreaming !== false,
            freeAllowanceNote: sp.freeAllowanceNote || "",
            privacyNote: sp.privacyNote || "Custom external provider.",
            verifiedModels: new Map(sp.verifiedModels || []),
            modelCooldownUntil: new Map(),
            envKeyCooldownUntil: 0,
            envKeyStats: createEmptyEnvKeyStats(this.nowImpl()),
            status: "unconfigured",
            lastTestedAt: null,
            lastTestResult: null,
            stats: createEmptyStats(this.nowImpl()),
          };
          this.refreshProviderStatus(rec);
          this.providers.set(rec.id, rec);
        }
      }
    } catch {
      // Never crash startup on corrupt vault; keep built-in defaults
    }
  }

  private saveVault(): void {
    if (!this.vaultDir || !this.vaultFile || !this.masterKey) return;
    try {
      fs.mkdirSync(this.vaultDir, { recursive: true, mode: 0o700 });
      const providers: PersistedVaultProvider[] = Array.from(this.providers.values()).map((p) => ({
        id: p.id,
        templateId: p.templateId,
        name: p.name,
        kind: p.kind,
        builtin: p.builtin,
        enabled: p.enabled,
        priority: p.priority,
        endpoint: p.endpoint,
        model: p.model,
        fallbackModels: p.fallbackModels,
        availableFreeModels: p.availableFreeModels,
        costClassification: p.costClassification,
        apiKeyEnvVar: p.apiKeyEnvVar,
        accountIdEnvVar: p.accountIdEnvVar,
        supportsMultimodal: p.supportsMultimodal,
        supportsTools: p.supportsTools,
        supportsStreaming: p.supportsStreaming,
        freeAllowanceNote: p.freeAllowanceNote,
        privacyNote: p.privacyNote,
        verifiedModels: Array.from(p.verifiedModels.entries()),
        keys: p.keys.map((k) => ({
          id: k.id,
          label: k.label,
          enabled: k.enabled,
          addedAt: k.addedAt,
          secret: encryptSecret(k.value, this.masterKey!),
        })),
        accountId: p.runtimeAccountId ? encryptSecret(p.runtimeAccountId, this.masterKey!) : undefined,
      }));
      const payload: PersistedVaultFile = {
        version: 1,
        updatedAt: new Date(this.nowImpl()).toISOString(),
        policy: this.getPolicy(),
        claimedAdminHash: null,
        providers,
      };
      const tmp = `${this.vaultFile}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify(payload, null, 2), { mode: 0o600 });
      fs.renameSync(tmp, this.vaultFile);
    } catch {
      // Keep running in memory if filesystem is read-only
    }
  }

  private getAllKnownSecrets(p?: ProviderRecord): string[] {
    const out: string[] = [];
    const list = p ? [p] : Array.from(this.providers.values());
    for (const rec of list) {
      const envVal = rec.apiKeyEnvVar ? this.env[rec.apiKeyEnvVar]?.trim() : "";
      if (envVal) out.push(envVal);
      for (const k of rec.keys) {
        if (k.value) out.push(k.value);
      }
    }
    const extraEnvKeys = [
      "ANKITA_ADMIN_PASSCODE",
      "ANKITA_SESSION_SECRET",
      "ANKITA_SECRETS_KEY",
      "ANKITA_GITHUB_TOKEN",
      "CLOUDFLARE_API_TOKEN",
      "REDIS_URL",
      "FIREBASE_SERVICE_ACCOUNT_JSON",
    ];
    for (const envName of extraEnvKeys) {
      const val = this.env[envName]?.trim();
      if (val) out.push(val);
    }
    return out;
  }

  // -------------------------------------------------------------------------
  // Credential & Multi-Key Safe Rotation
  // -------------------------------------------------------------------------
  private getEnvKey(p: ProviderRecord): string {
    return (p.apiKeyEnvVar ? this.env[p.apiKeyEnvVar]?.trim() : "") || "";
  }

  private getAccountId(p: ProviderRecord): string {
    return (
      p.runtimeAccountId?.trim() ||
      (p.accountIdEnvVar ? this.env[p.accountIdEnvVar]?.trim() : "") ||
      ""
    );
  }

  private getAllConfiguredKeySlots(
    p: ProviderRecord
  ): Array<{ id: string; label: string; value: string; source: "env" | "vault" | "runtime"; enabled: boolean; cooldownUntil: number }> {
    const slots: Array<{
      id: string;
      label: string;
      value: string;
      source: "env" | "vault" | "runtime";
      enabled: boolean;
      cooldownUntil: number;
    }> = [];
    const envVal = this.getEnvKey(p);
    if (envVal) {
      slots.push({
        id: "env",
        label: "Environment Key",
        value: envVal,
        source: "env",
        enabled: true,
        cooldownUntil: p.envKeyCooldownUntil,
      });
    }
    for (const k of p.keys) {
      if (k.value.trim()) {
        slots.push({
          id: k.id,
          label: k.label,
          value: k.value,
          source: k.source,
          enabled: k.enabled,
          cooldownUntil: k.cooldownUntil,
        });
      }
    }
    return slots;
  }

  private pickAvailableKey(
    p: ProviderRecord,
    forcedKeyId?: string
  ): { id: string; value: string; source: "env" | "vault" | "runtime" } | null {
    const now = this.nowImpl();
    const slots = this.getAllConfiguredKeySlots(p);
    if (forcedKeyId) {
      const exact = slots.find((s) => s.id === forcedKeyId);
      return exact ? { id: exact.id, value: exact.value, source: exact.source } : null;
    }
    const enabled = slots.filter((s) => s.enabled);
    if (enabled.length === 0) return null;
    const ready = enabled.filter((s) => s.cooldownUntil <= now);
    if (ready.length === 0) return null;
    const idx = p.rotationCursor % ready.length;
    p.rotationCursor = (p.rotationCursor + 1) % Math.max(1, ready.length);
    const chosen = ready[idx];
    return { id: chosen.id, value: chosen.value, source: chosen.source };
  }

  private getPrimaryKeyDisplay(p: ProviderRecord): { value: string; source: "env" | "vault" | "runtime" | "none" } {
    const slots = this.getAllConfiguredKeySlots(p).filter((s) => s.enabled);
    if (slots.length === 0) return { value: "", source: "none" };
    return { value: slots[0].value, source: slots[0].source };
  }

  public isConfigured(p: ProviderRecord): boolean {
    const hasKey = this.getAllConfiguredKeySlots(p).some((s) => s.enabled);
    if (!hasKey) return false;
    if (p.accountIdEnvVar && !this.getAccountId(p)) return false;
    return true;
  }

  public hasAnyConfiguredProvider(): boolean {
    for (const p of this.providers.values()) {
      if (!p.enabled) continue;
      if (this.freeOnly && p.costClassification === "paid") continue;
      if (this.isConfigured(p)) return true;
    }
    return false;
  }

  public hasConfiguredGemini(): boolean {
    const p = this.providers.get("gemini");
    if (!p || !p.enabled) return false;
    if (this.freeOnly && p.costClassification === "paid") return false;
    return this.isConfigured(p);
  }

  public getAvailableGeminiKey(): {
    apiKey: string;
    keyId: string;
    source: "env" | "vault" | "runtime";
  } | null {
    const p = this.providers.get("gemini");
    if (!p || !p.enabled) return null;
    if (this.freeOnly && p.costClassification === "paid") return null;
    const chosen = this.pickAvailableKey(p);
    if (!chosen || !chosen.value.trim()) return null;
    return {
      apiKey: chosen.value.trim(),
      keyId: chosen.id,
      source: chosen.source,
    };
  }

  public isGeminiModelCoolingDown(model: string): boolean {
    const p = this.providers.get("gemini");
    if (!p || !model) return false;
    const now = this.nowImpl();
    const until = p.modelCooldownUntil.get(model);
    if (!until) return false;
    if (until <= now) {
      p.modelCooldownUntil.delete(model);
      return false;
    }
    return true;
  }

  public recordGeminiModelFailure(
    model: string,
    err: unknown
  ): {
    recorded: boolean;
    wasAlreadyCooling: boolean;
    kind: ErrorKind;
    cooldownMs: number;
    label: string;
  } {
    const p = this.providers.get("gemini");
    const knownSecrets = p ? this.getAllKnownSecrets(p) : this.getAllKnownSecrets();
    const classified = classifyProviderError(err, knownSecrets);

    // Never place models on cooldown for permanent client/auth/input errors.
    if (
      classified.kind === "auth_invalid" ||
      classified.kind === "permission_denied" ||
      classified.kind === "billing_required" ||
      classified.httpStatus === 400 ||
      classified.httpStatus === 422
    ) {
      return {
        recorded: false,
        wasAlreadyCooling: false,
        kind: classified.kind,
        cooldownMs: 0,
        label: classified.kind,
      };
    }

    let cooldownMs = 0;
    let label = "";
    if (classified.kind === "quota_exhausted") {
      cooldownMs = 10 * 60 * 1000;
      label = "daily quota exceeded";
    } else if (classified.kind === "rate_limit") {
      cooldownMs = 60 * 1000;
      label = "temporary rate limit (429)";
    } else if (classified.kind === "model_unavailable") {
      cooldownMs = 15 * 60 * 1000;
      label = "model unavailable (404)";
    } else if (classified.kind === "timeout") {
      cooldownMs = classified.cooldownMs; // 30s
      label = "request timeout";
    } else {
      return {
        recorded: false,
        wasAlreadyCooling: false,
        kind: classified.kind,
        cooldownMs: 0,
        label: classified.kind,
      };
    }

    if (!p || !model) {
      return {
        recorded: false,
        wasAlreadyCooling: false,
        kind: classified.kind,
        cooldownMs,
        label,
      };
    }

    const now = this.nowImpl();
    const existingUntil = p.modelCooldownUntil.get(model) ?? 0;
    const wasAlreadyCooling = existingUntil > now;
    const nextUntil = now + cooldownMs;
    // Never shorten an active longer cooldown (e.g. a 429 during an active 10m quota or 15m 404 cooldown).
    if (nextUntil > existingUntil) {
      p.modelCooldownUntil.set(model, nextUntil);
    }
    return {
      recorded: true,
      wasAlreadyCooling,
      kind: classified.kind,
      cooldownMs,
      label,
    };
  }

  public redactErrorText(err: unknown): string {
    const raw = err instanceof Error ? err.message : String(err);
    return redactSecrets(raw, this.getAllKnownSecrets());
  }

  private resolveEndpoint(p: ProviderRecord): string {
    if (p.endpoint.includes("{ACCOUNT_ID}")) {
      return p.endpoint.replace("{ACCOUNT_ID}", encodeURIComponent(this.getAccountId(p)));
    }
    return p.endpoint;
  }

  // -------------------------------------------------------------------------
  // Free Model & Policy Eligibility Checker
  // -------------------------------------------------------------------------
  public checkModelEligibility(p: ProviderRecord, modelId: string): ModelEligibility {
    const model = (modelId || "").trim();
    if (!model) {
      return {
        model: "",
        verifiedFree: false,
        classification: "unverified",
        reason: "Empty model name.",
        supportsStreaming: false,
      };
    }

    // If provider itself is classified paid
    if (p.costClassification === "paid") {
      return {
        model,
        verifiedFree: false,
        classification: "paid_blocked",
        reason: `${p.name} is classified as a paid provider. Blocked while FREE_ONLY is enabled.`,
        supportsStreaming: true,
        supportsMultimodal: p.supportsMultimodal,
        supportsTools: p.supportsTools,
      };
    }

    // Hard block known paid models under FREE_ONLY policy
    for (const pat of KNOWN_PAID_PATTERNS) {
      if (pat.test(model)) {
        return {
          model,
          verifiedFree: false,
          classification: "paid_blocked",
          reason: "Blocked by FREE_ONLY policy (known paid model).",
          supportsStreaming: false,
        };
      }
    }

    const cached = p.verifiedModels.get(model);
    if (cached && cached.classification === "paid_blocked") {
      return cached;
    }

    if (p.id === "openrouter" || p.templateId === "openrouter") {
      if (model === "openrouter/free" || model.endsWith(":free")) {
        return {
          model,
          verifiedFree: true,
          classification: "free_verified",
          reason: "Verified OpenRouter free-tier model (:free).",
          supportsStreaming: true,
          supportsTools: true,
        };
      }
      return {
        model,
        verifiedFree: false,
        classification: "paid_blocked",
        reason: "OpenRouter models without ':free' are blocked in FREE_ONLY mode.",
        supportsStreaming: false,
      };
    }

    const allowlist = VERIFIED_FREE_MODELS[p.id] || VERIFIED_FREE_MODELS[p.templateId];
    if (allowlist && allowlist.includes(model)) {
      return {
        model,
        verifiedFree: true,
        classification: "free_verified",
        reason: `Verified free-tier model on ${p.name}.`,
        supportsStreaming: true,
        supportsMultimodal: p.supportsMultimodal,
        supportsTools: p.supportsTools,
      };
    }

    if (cached?.verifiedFree) {
      return cached;
    }

    if (p.costClassification === "free_only" && !p.builtin && p.availableFreeModels.includes(model)) {
      return {
        model,
        verifiedFree: true,
        classification: "free_verified",
        reason: "Explicitly confirmed free-tier by admin.",
        supportsStreaming: true,
      };
    }

    return {
      model,
      verifiedFree: false,
      classification: "unverified",
      reason: "Model free-tier eligibility is not verified. Blocked under FREE_ONLY policy.",
      supportsStreaming: false,
    };
  }

  private isModelAllowedUnderPolicy(p: ProviderRecord, modelId: string): { allowed: boolean; reason: string } {
    const elig = this.checkModelEligibility(p, modelId);
    if (this.freeOnly) {
      return { allowed: elig.verifiedFree, reason: elig.reason };
    }
    if (!modelId.trim()) return { allowed: false, reason: "Model name is required." };
    return { allowed: true, reason: "Allowed (admin authorized non-free-only policy)." };
  }

  public async verifyOpenRouterLiveFreeModels(): Promise<{
    verified: string[];
    blockedCount: number;
    error?: string;
  }> {
    const p = this.providers.get("openrouter");
    if (!p) return { verified: [], blockedCount: 0, error: "OpenRouter provider missing." };
    try {
      const controller = new AbortController();
      const t = setTimeout(() => controller.abort(), 8000);
      const res = await this.fetchImpl("https://openrouter.ai/api/v1/models", {
        signal: controller.signal,
        headers: { Accept: "application/json" },
      });
      clearTimeout(t);
      if (!res.ok) return { verified: [], blockedCount: 0, error: `HTTP ${res.status}` };
      const json = (await res.json()) as {
        data?: Array<{
          id?: string;
          pricing?: { prompt?: string | number; completion?: string | number };
        }>;
      };
      const verified: string[] = ["openrouter/free"];
      let blockedCount = 0;
      for (const item of json.data || []) {
        const id = String(item.id || "").trim();
        if (!id) continue;
        const promptPrice = Number(item.pricing?.prompt ?? 1);
        const completionPrice = Number(item.pricing?.completion ?? 1);
        if (promptPrice === 0 && completionPrice === 0 && id.endsWith(":free")) {
          verified.push(id);
          p.verifiedModels.set(id, {
            model: id,
            verifiedFree: true,
            classification: "free_verified",
            reason: "Live-verified $0 prompt & completion pricing on OpenRouter.",
            supportsStreaming: true,
            supportsTools: true,
          });
        } else {
          blockedCount += 1;
          if (!id.endsWith(":free") && id !== "openrouter/free") {
            p.verifiedModels.set(id, {
              model: id,
              verifiedFree: false,
              classification: "paid_blocked",
              reason: "Live pricing > $0 — blocked by FREE_ONLY mode.",
              supportsStreaming: false,
            });
          }
        }
      }
      p.availableFreeModels = Array.from(new Set(verified)).slice(0, 24);
      this.refreshProviderStatus(p);
      this.saveVault();
      return { verified: p.availableFreeModels, blockedCount };
    } catch (err) {
      return {
        verified: [],
        blockedCount: 0,
        error: redactSecrets(err instanceof Error ? err.message : String(err), this.getAllKnownSecrets()),
      };
    }
  }

  // -------------------------------------------------------------------------
  // Quota Rollover, Health Status, Per-Key & Per-Model Cooldowns
  // -------------------------------------------------------------------------
  private rolloverCountersIfNeeded(p: ProviderRecord): void {
    const now = this.nowImpl();
    const dk = getDayKey(now);
    const mk = getMonthKey(now);
    if (p.stats.dayKey !== dk) {
      p.stats.dayKey = dk;
      p.stats.dailyRequests = 0;
      p.stats.dailyErrors = 0;
      p.stats.dailyRateLimits = 0;
      p.stats.dailyFailoversOut = 0;
    }
    if (p.stats.monthKey !== mk) {
      p.stats.monthKey = mk;
      p.stats.monthlyRequests = 0;
    }
    if (p.envKeyStats.dayKey !== dk) {
      p.envKeyStats.dayKey = dk;
      p.envKeyStats.dailyRequests = 0;
    }
    for (const k of p.keys) {
      if (k.dayKey !== dk) {
        k.dayKey = dk;
        k.dailyRequests = 0;
      }
      if (k.cooldownUntil > 0 && k.cooldownUntil <= now) {
        k.cooldownUntil = 0;
      }
    }
    if (p.envKeyCooldownUntil > 0 && p.envKeyCooldownUntil <= now) {
      p.envKeyCooldownUntil = 0;
    }
    for (const [m, until] of p.modelCooldownUntil.entries()) {
      if (until <= now) p.modelCooldownUntil.delete(m);
    }
  }

  private refreshProviderStatus(p: ProviderRecord): void {
    this.rolloverCountersIfNeeded(p);
    const now = this.nowImpl();
    if (!p.enabled) {
      p.status = "disabled";
      return;
    }
    if (this.freeOnly && p.costClassification === "paid") {
      p.status = "paid_blocked";
      return;
    }
    if (!this.isConfigured(p)) {
      p.status = "unconfigured";
      return;
    }
    const check = this.isModelAllowedUnderPolicy(p, p.model);
    if (!check.allowed) {
      p.status = this.checkModelEligibility(p, p.model).classification === "paid_blocked" ? "paid_blocked" : "unverified";
      return;
    }
    const enabledKeys = this.getAllConfiguredKeySlots(p).filter((s) => s.enabled);
    const anyReadyKey = enabledKeys.some((s) => s.cooldownUntil <= now);
    if (!anyReadyKey && enabledKeys.length > 0) {
      p.status =
        p.stats.lastErrorCode === "auth_invalid" || p.stats.lastErrorCode === "permission_denied"
          ? "auth_error"
          : "cooling_down";
      return;
    }
    if (p.stats.cooldownUntil > now) {
      p.status =
        p.stats.lastErrorCode === "auth_invalid" || p.stats.lastErrorCode === "permission_denied"
          ? "auth_error"
          : "cooling_down";
      return;
    }
    if (p.stats.cooldownUntil > 0 && p.stats.cooldownUntil <= now) {
      p.stats.cooldownUntil = 0;
      p.stats.consecutiveFailures = 0;
    }
    p.status = "operational";
  }

  private recordRateLimitHeaders(p: ProviderRecord, headers: Headers | Record<string, string> | undefined): void {
    if (!headers) return;
    const get = (key: string): string | null => {
      if (typeof (headers as Headers).get === "function") {
        return (headers as Headers).get(key);
      }
      const rec = headers as Record<string, string>;
      return rec[key] ?? rec[key.toLowerCase()] ?? null;
    };
    const remReq = get("x-ratelimit-remaining-requests");
    const limReq = get("x-ratelimit-limit-requests");
    const remTok = get("x-ratelimit-remaining-tokens");
    const resetReq = get("x-ratelimit-reset-requests");
    if (remReq !== null && Number.isFinite(Number(remReq))) p.stats.providerRemainingRequests = Number(remReq);
    if (limReq !== null && Number.isFinite(Number(limReq))) p.stats.providerLimitRequests = Number(limReq);
    if (remTok !== null && Number.isFinite(Number(remTok))) p.stats.providerRemainingTokens = Number(remTok);
    if (resetReq) p.stats.providerResetAt = resetReq;
  }

  private recordKeySuccess(p: ProviderRecord, keyId: string): void {
    const nowIso = new Date(this.nowImpl()).toISOString();
    if (keyId === "env") {
      p.envKeyStats.dailyRequests += 1;
      p.envKeyStats.totalRequests += 1;
      p.envKeyStats.lastUsedAt = nowIso;
      p.envKeyCooldownUntil = 0;
      return;
    }
    const k = p.keys.find((x) => x.id === keyId);
    if (k) {
      k.dailyRequests += 1;
      k.totalRequests += 1;
      k.lastUsedAt = nowIso;
      k.cooldownUntil = 0;
    }
  }

  private recordKeyFailure(p: ProviderRecord, keyId: string, err: ClassifiedError): void {
    const now = this.nowImpl();
    const shouldCoolKey =
      err.kind === "rate_limit" ||
      err.kind === "quota_exhausted" ||
      err.kind === "auth_invalid" ||
      err.kind === "permission_denied";
    if (keyId === "env") {
      p.envKeyStats.dailyRequests += 1;
      p.envKeyStats.totalRequests += 1;
      p.envKeyStats.totalErrors += 1;
      if (err.kind === "rate_limit" || err.kind === "quota_exhausted") {
        p.envKeyStats.rateLimitHits += 1;
      }
      p.envKeyStats.lastErrorCode = err.kind;
      p.envKeyStats.lastErrorMessage = err.message;
      // Do NOT cool the key down for model-specific quota limits if another model on the same key works
      if (shouldCoolKey && err.kind !== "quota_exhausted" && err.cooldownMs > 0) {
        p.envKeyCooldownUntil = now + err.cooldownMs;
      }
      return;
    }
    const k = p.keys.find((x) => x.id === keyId);
    if (k) {
      k.dailyRequests += 1;
      k.totalRequests += 1;
      k.totalErrors += 1;
      if (err.kind === "rate_limit" || err.kind === "quota_exhausted") {
        k.rateLimitHits += 1;
      }
      k.lastErrorCode = err.kind;
      k.lastErrorMessage = err.message;
      if (shouldCoolKey && err.cooldownMs > 0 && (err.kind === "auth_invalid" || err.kind === "permission_denied" || err.kind === "rate_limit")) {
        k.cooldownUntil = now + err.cooldownMs;
      }
    }
  }

  private recordSuccess(p: ProviderRecord, latencyMs: number, keyId?: string): void {
    this.rolloverCountersIfNeeded(p);
    const now = this.nowImpl();
    p.stats.totalRequests += 1;
    p.stats.dailyRequests += 1;
    p.stats.monthlyRequests += 1;
    p.stats.totalSuccesses += 1;
    p.stats.lastLatencyMs = latencyMs;
    p.stats.avgLatencyMs =
      p.stats.avgLatencyMs === null
        ? latencyMs
        : Math.round(p.stats.avgLatencyMs * 0.7 + latencyMs * 0.3);
    p.stats.lastSuccessAt = new Date(now).toISOString();
    p.stats.cooldownUntil = 0;
    p.stats.consecutiveFailures = 0;
    p.status = "operational";
    this.activeProviderId = p.id;
    if (keyId) this.recordKeySuccess(p, keyId);
  }

  private recordFailure(p: ProviderRecord, err: ClassifiedError, didFailover: boolean, keyId?: string): void {
    this.rolloverCountersIfNeeded(p);
    const now = this.nowImpl();
    p.stats.totalRequests += 1;
    p.stats.dailyRequests += 1;
    p.stats.monthlyRequests += 1;
    p.stats.totalFailures += 1;
    p.stats.dailyErrors += 1;
    if (err.kind === "rate_limit" || err.kind === "quota_exhausted") {
      p.stats.dailyRateLimits += 1;
    }
    if (didFailover) {
      p.stats.dailyFailoversOut += 1;
    }
    p.stats.consecutiveFailures += 1;
    p.stats.lastErrorAt = new Date(now).toISOString();
    p.stats.lastErrorCode = err.kind;
    p.stats.lastErrorMessage = err.message;
    if (err.cooldownMs > 0) {
      p.stats.cooldownUntil = now + err.cooldownMs;
    }
    if (keyId) this.recordKeyFailure(p, keyId, err);
    this.refreshProviderStatus(p);
  }

  private pushFailoverLog(entry: Omit<FailoverLogEntry, "id" | "timestamp">): FailoverLogEntry {
    const full: FailoverLogEntry = {
      ...entry,
      id: `fo-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
      timestamp: new Date(this.nowImpl()).toISOString(),
    };
    this.failoverLogs.unshift(full);
    if (this.failoverLogs.length > 100) {
      this.failoverLogs.length = 100;
    }
    return full;
  }

  private getEligibleProviders(hasMultimodal: boolean): ProviderRecord[] {
    const list = Array.from(this.providers.values());
    for (const p of list) {
      this.refreshProviderStatus(p);
    }
    return list
      .filter((p) => p.enabled && this.isConfigured(p) && p.status === "operational")
      .filter((p) => !hasMultimodal || p.supportsMultimodal)
      .sort((a, b) => a.priority - b.priority);
  }

  private getCandidateModels(p: ProviderRecord): string[] {
    const now = this.nowImpl();
    const candidates = [p.model, ...p.fallbackModels];
    const seen = new Set<string>();
    const allowed: string[] = [];
    for (const m of candidates) {
      if (!m || seen.has(m)) continue;
      seen.add(m);
      const check = this.isModelAllowedUnderPolicy(p, m);
      if (!check.allowed) continue;
      const coolUntil = p.modelCooldownUntil.get(m) ?? 0;
      if (coolUntil > now) continue;
      allowed.push(m);
    }
    return allowed;
  }

  // -------------------------------------------------------------------------
  // OpenAI-Compatible & Anthropic Streaming Executors
  // -------------------------------------------------------------------------
  private async executeOpenAICompatibleStream(
    p: ProviderRecord,
    model: string,
    apiKey: string,
    messages: NormalizedMessage[],
    temperature: number,
    maxTokens: number,
    parentSignal: AbortSignal,
    onDelta: (text: string) => void
  ): Promise<boolean> {
    const endpoint = this.resolveEndpoint(p);
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), this.requestTimeoutMs);
    const onParentAbort = () => controller.abort();
    parentSignal.addEventListener("abort", onParentAbort, { once: true });

    let emittedAny = false;
    try {
      const headers: Record<string, string> = {
        "Content-Type": "application/json",
        Authorization: `Bearer ${apiKey}`,
        ...p.extraHeaders,
      };
      const res = await this.fetchImpl(endpoint, {
        method: "POST",
        headers,
        signal: controller.signal,
        body: JSON.stringify({
          model,
          messages,
          stream: true,
          temperature,
          max_tokens: maxTokens,
        }),
      });

      this.recordRateLimitHeaders(p, res.headers);

      if (!res.ok) {
        const retryAfterMs = parseRetryAfterMs(res.headers.get("retry-after"));
        let errText = "";
        try {
          errText = (await res.text()).slice(0, 300);
        } catch {
          // Ignore body read error
        }
        throw Object.assign(
          new Error(`${p.name} HTTP ${res.status}: ${redactSecrets(errText, [apiKey])}`),
          { httpStatus: res.status, retryAfterMs }
        );
      }

      const contentType = (res.headers.get("content-type") || "").toLowerCase();
      if (!contentType.includes("text/event-stream") || !res.body) {
        const json = (await res.json()) as {
          choices?: Array<{ message?: { content?: string } }>;
          result?: { response?: string };
        };
        const text = json?.choices?.[0]?.message?.content ?? json?.result?.response;
        if (typeof text === "string" && text.length > 0) {
          emittedAny = true;
          onDelta(text);
          return true;
        }
        throw new Error(`${p.name} returned empty response`);
      }

      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";

      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split("\n");
        buffer = lines.pop() ?? "";
        for (const rawLine of lines) {
          const line = rawLine.trim();
          if (!line.startsWith("data:")) continue;
          const payload = line.slice(5).trim();
          if (!payload || payload === "[DONE]") continue;
          try {
            const parsed = JSON.parse(payload) as {
              choices?: Array<{ delta?: { content?: string } }>;
              response?: string;
            };
            const chunk = parsed?.choices?.[0]?.delta?.content ?? parsed?.response;
            if (typeof chunk === "string" && chunk.length > 0) {
              emittedAny = true;
              onDelta(chunk);
            }
          } catch {
            // Ignore malformed SSE keepalive frames
          }
        }
      }

      if (!emittedAny) {
        throw new Error(`${p.name} returned empty stream`);
      }
      return true;
    } catch (err) {
      if (emittedAny) {
        throw Object.assign(err instanceof Error ? err : new Error(String(err)), {
          partialStreamed: true,
        });
      }
      throw err;
    } finally {
      clearTimeout(timeout);
      parentSignal.removeEventListener("abort", onParentAbort);
    }
  }

  private async executeAnthropicStream(
    p: ProviderRecord,
    model: string,
    apiKey: string,
    messages: NormalizedMessage[],
    temperature: number,
    maxTokens: number,
    parentSignal: AbortSignal,
    onDelta: (text: string) => void
  ): Promise<boolean> {
    const endpoint = this.resolveEndpoint(p);
    const systemText = messages
      .filter((m) => m.role === "system")
      .map((m) => m.content)
      .join("\n\n");
    const nonSystem = messages
      .filter((m) => m.role !== "system")
      .map((m) => ({ role: m.role, content: m.content }));

    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), this.requestTimeoutMs);
    const onParentAbort = () => controller.abort();
    parentSignal.addEventListener("abort", onParentAbort, { once: true });

    let emittedAny = false;
    try {
      const res = await this.fetchImpl(endpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-api-key": apiKey,
          "anthropic-version": "2023-06-01",
          ...p.extraHeaders,
        },
        signal: controller.signal,
        body: JSON.stringify({
          model,
          system: systemText || undefined,
          messages: nonSystem.length > 0 ? nonSystem : [{ role: "user", content: "Hello" }],
          max_tokens: maxTokens,
          temperature,
          stream: true,
        }),
      });

      if (!res.ok) {
        const retryAfterMs = parseRetryAfterMs(res.headers.get("retry-after"));
        let errText = "";
        try {
          errText = (await res.text()).slice(0, 300);
        } catch {
          // ignore
        }
        throw Object.assign(
          new Error(`${p.name} HTTP ${res.status}: ${redactSecrets(errText, [apiKey])}`),
          { httpStatus: res.status, retryAfterMs }
        );
      }

      if (!res.body) {
        throw new Error(`${p.name} returned empty body`);
      }

      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split("\n");
        buffer = lines.pop() ?? "";
        for (const rawLine of lines) {
          const line = rawLine.trim();
          if (!line.startsWith("data:")) continue;
          const payload = line.slice(5).trim();
          if (!payload) continue;
          try {
            const parsed = JSON.parse(payload) as {
              type?: string;
              delta?: { type?: string; text?: string };
            };
            if (parsed.type === "content_block_delta" && parsed.delta?.text) {
              emittedAny = true;
              onDelta(parsed.delta.text);
            }
          } catch {
            // ignore keepalives
          }
        }
      }
      if (!emittedAny) {
        throw new Error(`${p.name} returned empty stream`);
      }
      return true;
    } catch (err) {
      if (emittedAny) {
        throw Object.assign(err instanceof Error ? err : new Error(String(err)), {
          partialStreamed: true,
        });
      }
      throw err;
    } finally {
      clearTimeout(timeout);
      parentSignal.removeEventListener("abort", onParentAbort);
    }
  }

  // -------------------------------------------------------------------------
  // Main Centralized Stream Execution with Automatic Failover & Key Rotation
  // -------------------------------------------------------------------------
  public async executeStream(req: StreamExecutionRequest): Promise<StreamExecutionResult> {
    const startAll = this.nowImpl();
    const failoverEvents: FailoverLogEntry[] = [];
    const eligible = this.getEligibleProviders(Boolean(req.hasMultimodal));

    if (eligible.length === 0) {
      return {
        ok: false,
        providerId: null,
        providerName: null,
        model: null,
        latencyMs: 0,
        attempts: 0,
        failoverEvents,
        error: {
          kind: "quota_exhausted",
          status: 429,
          message:
            "All configured free AI providers are temporarily unavailable or at their free quota limit. Zero-cost mode is active, so no paid API was called. Please wait a moment and try again.",
        },
      };
    }

    const fullMessages: NormalizedMessage[] = req.messages.some((m) => m.role === "system")
      ? req.messages
      : [{ role: "system", content: req.systemInstruction }, ...req.messages];

    let totalAttempts = 0;
    let lastClassified: ClassifiedError | null = null;

    for (let pIdx = 0; pIdx < eligible.length; pIdx++) {
      const provider = eligible[pIdx];
      const nextProvider = eligible[pIdx + 1] ?? null;
      const models = this.getCandidateModels(provider);

      if (models.length === 0) {
        const entry = this.pushFailoverLog({
          taskType: req.taskType,
          fromProvider: provider.id,
          toProvider: nextProvider?.id ?? null,
          model: provider.model,
          errorKind: "quota_exhausted",
          httpStatus: null,
          reason: "No verified eligible models available (or all models cooling down).",
          recovered: false,
        });
        failoverEvents.push(entry);
        req.onFailover?.(entry);
        continue;
      }

      if (provider.kind === "gemini" && !req.geminiExecutor) {
        continue;
      }

      let providerSucceeded = false;

      for (let mIdx = 0; mIdx < models.length; mIdx++) {
        const model = models[mIdx];
        const hasMoreModels = mIdx < models.length - 1;
        const maxRetries = this.maxTransientRetries;

        for (let retry = 0; retry <= maxRetries; retry++) {
          if (req.signal.aborted) {
            return {
              ok: false,
              providerId: provider.id,
              providerName: provider.name,
              model,
              latencyMs: this.nowImpl() - startAll,
              attempts: totalAttempts,
              failoverEvents,
            };
          }

          const selectedKey = this.pickAvailableKey(provider);
          if (!selectedKey) {
            break;
          }

          totalAttempts += 1;
          req.onProviderSelected?.({
            id: provider.id,
            name: provider.name,
            model,
            attempt: totalAttempts,
          });

          const t0 = this.nowImpl();
          try {
            let sources: Array<{ url: string; title?: string }> | undefined;
            if (provider.kind === "gemini" && req.geminiExecutor) {
              const res = await req.geminiExecutor({
                model,
                apiKey: selectedKey.value,
                keyId: selectedKey.id,
                signal: req.signal,
                onDelta: req.onDelta,
                onRateLimitHeaders: (h) => this.recordRateLimitHeaders(provider, h),
              });
              sources = res.sources;
            } else if (provider.kind === "anthropic") {
              await this.executeAnthropicStream(
                provider,
                model,
                selectedKey.value,
                fullMessages,
                req.temperature ?? 0.6,
                req.maxTokens ?? 1400,
                req.signal,
                req.onDelta
              );
            } else {
              await this.executeOpenAICompatibleStream(
                provider,
                model,
                selectedKey.value,
                fullMessages,
                req.temperature ?? 0.6,
                req.maxTokens ?? 1400,
                req.signal,
                req.onDelta
              );
            }

            const latencyMs = this.nowImpl() - t0;
            this.recordSuccess(provider, latencyMs, selectedKey.id);
            if (failoverEvents.length > 0) {
              failoverEvents[failoverEvents.length - 1].recovered = true;
            }
            providerSucceeded = true;
            return {
              ok: true,
              providerId: provider.id,
              providerName: provider.name,
              model,
              sources,
              latencyMs,
              attempts: totalAttempts,
              failoverEvents,
            };
          } catch (err) {
            const classified = classifyProviderError(err, this.getAllKnownSecrets(provider));
            lastClassified = classified;

            if (classified.kind === "partial_stream") {
              this.recordFailure(provider, classified, false, selectedKey.id);
              return {
                ok: false,
                providerId: provider.id,
                providerName: provider.name,
                model,
                latencyMs: this.nowImpl() - startAll,
                attempts: totalAttempts,
                failoverEvents,
                error: { kind: classified.kind, status: 500, message: classified.message },
              };
            }

            // Record per-model cooldown when a model hits daily quota or is unavailable
            if (classified.kind === "quota_exhausted" || classified.kind === "model_unavailable") {
              provider.modelCooldownUntil.set(model, this.nowImpl() + classified.cooldownMs);
            }

            // Bounded exponential backoff ONLY for transient failures
            if (classified.shouldRetryTransient && retry < maxRetries && !req.signal.aborted) {
              const delay =
                classified.retryAfterMs && classified.retryAfterMs <= 3000
                  ? classified.retryAfterMs
                  : this.retryBaseDelayMs * Math.pow(2, retry);
              await sleep(delay, req.signal);
              continue;
            }

            // If a second healthy key exists on auth/rate errors, try rotating to it once on this provider
            if (classified.kind === "auth_invalid" || classified.kind === "permission_denied") {
              this.recordKeyFailure(provider, selectedKey.id, classified);
              const altKey = this.pickAvailableKey(provider);
              if (altKey && altKey.id !== selectedKey.id && retry < maxRetries) {
                continue;
              }
            }

            const skipRemainingModels =
              classified.kind === "auth_invalid" ||
              classified.kind === "permission_denied" ||
              classified.kind === "billing_required" ||
              classified.kind === "network" ||
              (classified.kind === "timeout" && provider.kind !== "gemini") ||
              classified.kind === "server_transient";

            const targetNext =
              hasMoreModels && !skipRemainingModels ? provider.id : nextProvider?.id ?? null;

            const logEntry = this.pushFailoverLog({
              taskType: req.taskType,
              fromProvider: `${provider.id}:${model}`,
              toProvider: targetNext,
              model,
              errorKind: classified.kind,
              httpStatus: classified.httpStatus,
              reason: classified.message,
              recovered: false,
            });
            failoverEvents.push(logEntry);
            req.onFailover?.(logEntry);

            if (!hasMoreModels || skipRemainingModels) {
              this.recordFailure(provider, classified, Boolean(nextProvider), selectedKey.id);
              break;
            }
            this.recordKeyFailure(provider, selectedKey.id, classified);
            break;
          }
        }
        if (providerSucceeded) break;
        if (
          lastClassified &&
          (lastClassified.kind === "auth_invalid" ||
            lastClassified.kind === "permission_denied" ||
            lastClassified.kind === "billing_required" ||
            lastClassified.kind === "network" ||
            (lastClassified.kind === "timeout" && provider.kind !== "gemini") ||
            lastClassified.kind === "server_transient")
        ) {
          break;
        }
      }
    }

    const statusCode =
      lastClassified?.kind === "auth_invalid"
        ? 401
        : lastClassified?.kind === "permission_denied"
        ? 403
        : lastClassified?.kind === "timeout"
        ? 504
        : 429;

    return {
      ok: false,
      providerId: null,
      providerName: null,
      model: null,
      latencyMs: this.nowImpl() - startAll,
      attempts: totalAttempts,
      failoverEvents,
      error: {
        kind: lastClassified?.kind ?? "quota_exhausted",
        status: statusCode,
        message: this.freeOnly
          ? "All free AI providers are temporarily unavailable or rate-limited right now. Zero-cost mode kept billing off. Please retry shortly."
          : "All enabled AI providers are temporarily unavailable right now. Please check Tools/Settings → AI API Manager.",
      },
    };
  }

  public async executeText(req: TextExecutionRequest): Promise<TextExecutionResult> {
    let buffered = "";
    const controller = new AbortController();
    const signal = req.signal ?? controller.signal;

    const streamRes = await this.executeStream({
      taskType: req.taskType,
      messages: req.messages,
      systemInstruction: req.systemInstruction,
      hasMultimodal: req.hasMultimodal,
      temperature: req.temperature,
      maxTokens: req.maxTokens,
      signal,
      onDelta: (chunk) => {
        buffered += chunk;
      },
      geminiExecutor: req.geminiExecutor
        ? async ({ model, apiKey, keyId }) => {
            const out = await req.geminiExecutor!({ model, apiKey, keyId });
            if (out.text) {
              buffered += out.text;
              return { emittedAny: true, sources: out.sources };
            }
            return { emittedAny: false, sources: out.sources };
          }
        : undefined,
    });

    return {
      ok: streamRes.ok && buffered.trim().length > 0,
      text: buffered.trim(),
      providerId: streamRes.providerId,
      providerName: streamRes.providerName,
      model: streamRes.model,
      sources: streamRes.sources,
      latencyMs: streamRes.latencyMs,
      attempts: streamRes.attempts,
      error: streamRes.error,
    };
  }

  // -------------------------------------------------------------------------
  // Live Connection Tester (Real Ping — Never Fakes Connected!)
  // -------------------------------------------------------------------------
  public async testProvider(id: string, keyId?: string): Promise<{
    ok: boolean;
    latencyMs: number | null;
    message: string;
    status: ProviderStatus;
    model: string;
  }> {
    const p = this.providers.get(id);
    if (!p) {
      return { ok: false, latencyMs: null, message: "Provider not found.", status: "error", model: "" };
    }
    if (this.freeOnly && p.costClassification === "paid") {
      const msg = `${p.name} is classified as Paid. Blocked while FREE_ONLY mode is active.`;
      p.lastTestResult = { ok: false, latencyMs: null, message: msg, at: new Date(this.nowImpl()).toISOString() };
      p.lastTestedAt = p.lastTestResult.at;
      this.refreshProviderStatus(p);
      return { ok: false, latencyMs: null, message: msg, status: p.status, model: p.model };
    }
    if (!this.isConfigured(p)) {
      const msg = p.accountIdEnvVar
        ? `Missing API key or Account ID (${p.apiKeyEnvVar} / ${p.accountIdEnvVar}).`
        : `Missing API key for ${p.name}.`;
      p.lastTestResult = { ok: false, latencyMs: null, message: msg, at: new Date(this.nowImpl()).toISOString() };
      p.lastTestedAt = p.lastTestResult.at;
      this.refreshProviderStatus(p);
      return { ok: false, latencyMs: null, message: msg, status: p.status, model: p.model };
    }

    const check = this.isModelAllowedUnderPolicy(p, p.model);
    if (!check.allowed) {
      p.lastTestResult = {
        ok: false,
        latencyMs: null,
        message: check.reason,
        at: new Date(this.nowImpl()).toISOString(),
      };
      p.lastTestedAt = p.lastTestResult.at;
      this.refreshProviderStatus(p);
      return { ok: false, latencyMs: null, message: check.reason, status: p.status, model: p.model };
    }

    const picked = this.pickAvailableKey(p, keyId) ?? this.getAllConfiguredKeySlots(p).find((s) => s.enabled);
    if (!picked) {
      return { ok: false, latencyMs: null, message: "No enabled API key found.", status: p.status, model: p.model };
    }

    const t0 = this.nowImpl();
    try {
      if (p.kind === "gemini") {
        // Verify credential AND model availability without consuming generation quota
        const modelPath = encodeURIComponent(p.model.replace(/^models\//, ""));
        const res = await this.fetchImpl(
          `https://generativelanguage.googleapis.com/v1beta/models/${modelPath}?key=${encodeURIComponent(picked.value)}`,
          { method: "GET" }
        );
        const latencyMs = this.nowImpl() - t0;
        if (!res.ok) {
          throw Object.assign(new Error(`HTTP ${res.status}`), { httpStatus: res.status });
        }
        p.stats.cooldownUntil = 0;
        p.stats.lastSuccessAt = new Date(this.nowImpl()).toISOString();
        p.stats.lastLatencyMs = latencyMs;
        this.recordKeySuccess(p, picked.id);
        p.lastTestResult = {
          ok: true,
          latencyMs,
          message: `Connected & model "${p.model}" verified (${latencyMs}ms).`,
          at: p.stats.lastSuccessAt,
        };
      } else if (p.kind === "anthropic") {
        let output = "";
        await this.executeAnthropicStream(
          p,
          p.model,
          picked.value,
          [{ role: "user", content: "Reply with: OK" }],
          0,
          16,
          new AbortController().signal,
          (chunk) => {
            output += chunk;
          }
        );
        const latencyMs = this.nowImpl() - t0;
        p.stats.cooldownUntil = 0;
        p.stats.lastSuccessAt = new Date(this.nowImpl()).toISOString();
        p.stats.lastLatencyMs = latencyMs;
        this.recordKeySuccess(p, picked.id);
        p.lastTestResult = {
          ok: true,
          latencyMs,
          message: `Connected (${latencyMs}ms) — "${output.trim().slice(0, 24) || "OK"}"`,
          at: p.stats.lastSuccessAt,
        };
      } else {
        let output = "";
        await this.executeOpenAICompatibleStream(
          p,
          p.model,
          picked.value,
          [{ role: "user", content: "Reply with: OK" }],
          0,
          128,
          new AbortController().signal,
          (chunk) => {
            output += chunk;
          }
        );
        const latencyMs = this.nowImpl() - t0;
        p.stats.cooldownUntil = 0;
        p.stats.lastSuccessAt = new Date(this.nowImpl()).toISOString();
        p.stats.lastLatencyMs = latencyMs;
        this.recordKeySuccess(p, picked.id);
        p.lastTestResult = {
          ok: true,
          latencyMs,
          message: `Connected (${latencyMs}ms) — "${output.trim().slice(0, 24) || "OK"}"`,
          at: p.stats.lastSuccessAt,
        };
      }
      p.lastTestedAt = p.lastTestResult.at;
      this.refreshProviderStatus(p);
      return {
        ok: true,
        latencyMs: p.lastTestResult.latencyMs,
        message: p.lastTestResult.message,
        status: p.status,
        model: p.model,
      };
    } catch (err) {
      const classified = classifyProviderError(err, this.getAllKnownSecrets(p));
      this.recordFailure(p, classified, false, picked.id);
      p.lastTestResult = {
        ok: false,
        latencyMs: this.nowImpl() - t0,
        message: `${classified.kind}: ${classified.message}`,
        at: new Date(this.nowImpl()).toISOString(),
      };
      p.lastTestedAt = p.lastTestResult.at;
      return {
        ok: false,
        latencyMs: p.lastTestResult.latencyMs,
        message: p.lastTestResult.message,
        status: p.status,
        model: p.model,
      };
    }
  }

  // -------------------------------------------------------------------------
  // Admin Controls: CRUD, Multi-Key, Reorder, Policy Authorization
  // -------------------------------------------------------------------------
  public updatePolicy(input: {
    freeOnly: boolean;
    password: string;
    confirmDisableFreeOnly?: boolean;
    reason?: string;
  }): { ok: boolean; error?: string; policy?: RuntimePolicy } {
    // Switching back TO free-only is always allowed for authenticated admins
    if (input.freeOnly) {
      this.freeOnly = true;
      this.policyUpdatedAt = new Date(this.nowImpl()).toISOString();
      this.policyUpdatedReason = "Re-locked to strict FREE_ONLY mode.";
      for (const p of this.providers.values()) {
        this.refreshProviderStatus(p);
      }
      this.saveVault();
      return { ok: true, policy: this.getPolicy() };
    }

    // Disabling FREE_ONLY requires explicit password re-verification + checkbox confirmation
    const authCheck = this.verifyPasswordOnly(input.password);
    if (!authCheck) {
      return { ok: false, error: "Admin password verification failed." };
    }
    if (!input.confirmDisableFreeOnly) {
      return {
        ok: false,
        error: "Explicit confirmation is required before allowing paid providers or models.",
      };
    }
    this.freeOnly = false;
    this.policyUpdatedAt = new Date(this.nowImpl()).toISOString();
    this.policyUpdatedReason =
      (input.reason || "Explicitly authorized by admin").trim().slice(0, 140);
    for (const p of this.providers.values()) {
      this.refreshProviderStatus(p);
    }
    this.saveVault();
    return { ok: true, policy: this.getPolicy() };
  }

  public addProvider(input: {
    id?: string;
    templateId?: ProviderTemplateId;
    name: string;
    endpoint?: string;
    model: string;
    models?: string[];
    apiKey?: string;
    apiKeys?: Array<{ label?: string; apiKey: string }>;
    accountId?: string;
    priority?: number;
    enabled?: boolean;
    costClassification?: ProviderCostClass;
    freeConfirmed?: boolean;
    freeAllowanceNote?: string;
  }): { ok: boolean; error?: string; provider?: PublicProviderView } {
    const templateId: ProviderTemplateId = input.templateId || "custom";
    const template = PROVIDER_CATALOG.find((t) => t.id === templateId) || PROVIDER_CATALOG[7];
    const cleanName = (input.name || template.name).trim().slice(0, 48);
    const cleanModel = (input.model || template.defaultModel).trim().slice(0, 120);

    if (!cleanName || !cleanModel) {
      return { ok: false, error: "Provider name and primary model name are required." };
    }

    const endpointRaw = (input.endpoint || template.defaultEndpoint).trim();
    const safeUrl = isValidPublicHttpsEndpoint(endpointRaw);
    if (!safeUrl) {
      return {
        ok: false,
        error: "API Base URL must be a valid public HTTPS URL (localhost/private IPs are blocked).",
      };
    }

    const requestedClass: ProviderCostClass =
      input.costClassification || template.costClassification;

    // Enforce FREE_ONLY protection strictly!
    if (this.freeOnly) {
      if (requestedClass === "paid") {
        return {
          ok: false,
          error: `Paid provider "${cleanName}" is blocked while FREE_ONLY mode is enabled.`,
        };
      }
      if (!input.freeConfirmed) {
        return {
          ok: false,
          error: "FREE_ONLY mode requires explicitly confirming this provider model offers a free tier.",
        };
      }
      for (const pat of KNOWN_PAID_PATTERNS) {
        if (pat.test(cleanModel)) {
          return { ok: false, error: "Blocked by FREE_ONLY policy (known paid model)." };
        }
      }
      if (templateId === "openrouter" && cleanModel !== "openrouter/free" && !cleanModel.endsWith(":free")) {
        return {
          ok: false,
          error: "OpenRouter models without ':free' are blocked while FREE_ONLY mode is enabled.",
        };
      }
    }

    const rawId = (input.id || cleanName.toLowerCase().replace(/[^a-z0-9]+/g, "-")).replace(/^-|-$/g, "");
    const id = rawId.slice(0, 32) || `custom-${Date.now()}`;
    if (this.providers.has(id)) {
      return { ok: false, error: `Provider ID "${id}" already exists. Edit it instead.` };
    }

    const extraModels = (input.models || [])
      .map((m) => String(m || "").trim())
      .filter((m) => m && m !== cleanModel)
      .filter((m) => {
        if (!this.freeOnly) return true;
        return !KNOWN_PAID_PATTERNS.some((pat) => pat.test(m));
      });
    const allModels = Array.from(new Set([cleanModel, ...extraModels]));

    const nowIso = new Date(this.nowImpl()).toISOString();
    const keys: ProviderApiKeyRecord[] = [];
    if (input.apiKey?.trim()) {
      keys.push({
        id: `key-${Date.now()}-1`,
        label: `${cleanName} Key 1`,
        value: input.apiKey.trim(),
        source: this.vaultDir ? "vault" : "runtime",
        enabled: true,
        addedAt: nowIso,
        dailyRequests: 0,
        dayKey: getDayKey(this.nowImpl()),
        totalRequests: 0,
        totalErrors: 0,
        rateLimitHits: 0,
        cooldownUntil: 0,
        lastUsedAt: null,
        lastErrorCode: null,
        lastErrorMessage: null,
      });
    }
    for (const [i, item] of (input.apiKeys || []).entries()) {
      const val = String(item?.apiKey || "").trim();
      if (!val) continue;
      keys.push({
        id: `key-${Date.now()}-${i + 2}-${Math.random().toString(36).slice(2, 5)}`,
        label: (item.label || `${cleanName} Key ${keys.length + 1}`).trim().slice(0, 40),
        value: val,
        source: this.vaultDir ? "vault" : "runtime",
        enabled: true,
        addedAt: nowIso,
        dailyRequests: 0,
        dayKey: getDayKey(this.nowImpl()),
        totalRequests: 0,
        totalErrors: 0,
        rateLimitHits: 0,
        cooldownUntil: 0,
        lastUsedAt: null,
        lastErrorCode: null,
        lastErrorMessage: null,
      });
    }

    const verifiedModels = new Map<string, ModelEligibility>();
    for (const m of allModels) {
      verifiedModels.set(
        m,
        requestedClass === "paid"
          ? {
              model: m,
              verifiedFree: false,
              classification: "paid_blocked",
              reason: "Classified as paid provider model.",
              supportsStreaming: true,
            }
          : {
              model: m,
              verifiedFree: Boolean(input.freeConfirmed),
              classification: input.freeConfirmed ? "free_verified" : "unverified",
              reason: input.freeConfirmed
                ? "Explicitly confirmed free-tier by admin."
                : "Not yet verified as free.",
              supportsStreaming: true,
            }
      );
    }

    const rec: ProviderRecord = {
      id,
      templateId,
      name: cleanName,
      kind: template.protocol,
      builtin: false,
      enabled: input.enabled !== false,
      priority:
        typeof input.priority === "number" && Number.isFinite(input.priority)
          ? Math.max(1, Math.min(99, Math.round(input.priority)))
          : this.providers.size + 1,
      endpoint: endpointRaw.includes("{ACCOUNT_ID}") ? endpointRaw : safeUrl.href,
      model: cleanModel,
      fallbackModels: extraModels,
      availableFreeModels: allModels,
      costClassification: input.freeConfirmed && requestedClass !== "paid" ? "free_only" : requestedClass,
      apiKeyEnvVar: "",
      accountIdEnvVar: template.needsAccountId ? `CUSTOM_${id.toUpperCase()}_ACCOUNT` : undefined,
      keys,
      rotationCursor: 0,
      runtimeAccountId: input.accountId?.trim() || undefined,
      supportsMultimodal: template.supportsMultimodal,
      supportsTools: template.supportsTools,
      supportsStreaming: true,
      freeAllowanceNote: (
        input.freeAllowanceNote ||
        (requestedClass === "paid" ? "Paid API provider" : "Admin-verified free-tier provider")
      ).slice(0, 140),
      privacyNote: template.privacyNote,
      verifiedModels,
      modelCooldownUntil: new Map(),
      envKeyCooldownUntil: 0,
      envKeyStats: createEmptyEnvKeyStats(this.nowImpl()),
      status: "unconfigured",
      lastTestedAt: null,
      lastTestResult: null,
      stats: createEmptyStats(this.nowImpl()),
    };

    this.refreshProviderStatus(rec);
    this.providers.set(id, rec);
    this.saveVault();
    return { ok: true, provider: this.toPublicView(rec) };
  }

  /** Compatibility alias preserved for existing callers & tests. */
  public addCustomFreeProvider(input: {
    id?: string;
    name: string;
    endpoint: string;
    model: string;
    apiKey?: string;
    freeConfirmed: boolean;
    freeAllowanceNote?: string;
  }) {
    return this.addProvider({
      ...input,
      costClassification: "free_only",
    });
  }

  public updateProvider(
    id: string,
    patch: {
      name?: string;
      endpoint?: string;
      enabled?: boolean;
      priority?: number;
      model?: string;
      models?: string[];
      costClassification?: ProviderCostClass;
      freeAllowanceNote?: string;
      runtimeApiKey?: string;
      runtimeAccountId?: string;
    }
  ): { ok: boolean; error?: string; provider?: PublicProviderView } {
    const p = this.providers.get(id);
    if (!p) return { ok: false, error: "Provider not found." };

    if (typeof patch.endpoint === "string" && patch.endpoint.trim()) {
      const safe = isValidPublicHttpsEndpoint(patch.endpoint);
      if (!safe) {
        return {
          ok: false,
          error: "API Base URL must be a valid public HTTPS URL (localhost/private IPs are blocked).",
        };
      }
      p.endpoint = patch.endpoint.trim().includes("{ACCOUNT_ID}")
        ? patch.endpoint.trim()
        : safe.href;
    }

    if (typeof patch.costClassification === "string") {
      if (this.freeOnly && patch.costClassification === "paid" && patch.enabled !== false) {
        return { ok: false, error: "Paid classification cannot be active while FREE_ONLY is enabled." };
      }
      p.costClassification = patch.costClassification;
    }

    if (Array.isArray(patch.models)) {
      const cleaned = Array.from(new Set(patch.models.map((m) => String(m || "").trim()).filter(Boolean)));
      for (const m of cleaned) {
        if (this.freeOnly && KNOWN_PAID_PATTERNS.some((pat) => pat.test(m))) {
          return { ok: false, error: `Model "${m}" is blocked by FREE_ONLY policy.` };
        }
        if (this.freeOnly && (p.id === "openrouter" || p.templateId === "openrouter") && m !== "openrouter/free" && !m.endsWith(":free")) {
          return { ok: false, error: `OpenRouter model "${m}" must end with ':free' under FREE_ONLY mode.` };
        }
      }
      if (cleaned.length > 0) {
        p.availableFreeModels = cleaned;
        p.fallbackModels = cleaned.filter((m) => m !== p.model);
        if (!p.builtin && p.costClassification === "free_only") {
          for (const m of cleaned) {
            if (!p.verifiedModels.has(m)) {
              p.verifiedModels.set(m, {
                model: m,
                verifiedFree: true,
                classification: "free_verified",
                reason: "Added by admin on confirmed free provider.",
                supportsStreaming: true,
              });
            }
          }
        }
      }
    }

    if (typeof patch.model === "string" && patch.model.trim()) {
      const candidate = patch.model.trim();
      const check = this.isModelAllowedUnderPolicy(p, candidate);
      if (!check.allowed) {
        return { ok: false, error: check.reason };
      }
      p.model = candidate;
      if (!p.availableFreeModels.includes(candidate)) {
        p.availableFreeModels.unshift(candidate);
      }
      p.fallbackModels = p.availableFreeModels.filter((m) => m !== candidate);
    }

    if (typeof patch.name === "string" && patch.name.trim()) {
      p.name = patch.name.trim().slice(0, 48);
    }
    if (typeof patch.freeAllowanceNote === "string") {
      p.freeAllowanceNote = patch.freeAllowanceNote.trim().slice(0, 140);
    }
    if (typeof patch.enabled === "boolean") {
      if (patch.enabled && this.freeOnly && p.costClassification === "paid") {
        return { ok: false, error: "Paid providers cannot be enabled while FREE_ONLY mode is active." };
      }
      p.enabled = patch.enabled;
    }
    if (typeof patch.priority === "number" && Number.isFinite(patch.priority)) {
      p.priority = Math.max(1, Math.min(99, Math.round(patch.priority)));
    }
    if (typeof patch.runtimeApiKey === "string") {
      const val = patch.runtimeApiKey.trim();
      if (!val) {
        p.keys = [];
      } else if (p.keys.length > 0) {
        p.keys[0].value = val;
        p.keys[0].cooldownUntil = 0;
        p.keys[0].lastErrorCode = null;
        p.keys[0].lastErrorMessage = null;
      } else {
        p.keys.push({
          id: `key-${Date.now()}-1`,
          label: `${p.name} Key 1`,
          value: val,
          source: this.vaultDir ? "vault" : "runtime",
          enabled: true,
          addedAt: new Date(this.nowImpl()).toISOString(),
          dailyRequests: 0,
          dayKey: getDayKey(this.nowImpl()),
          totalRequests: 0,
          totalErrors: 0,
          rateLimitHits: 0,
          cooldownUntil: 0,
          lastUsedAt: null,
          lastErrorCode: null,
          lastErrorMessage: null,
        });
      }
      p.stats.cooldownUntil = 0;
      p.stats.consecutiveFailures = 0;
      p.stats.lastErrorCode = null;
      p.modelCooldownUntil.clear();
    }
    if (typeof patch.runtimeAccountId === "string") {
      p.runtimeAccountId = patch.runtimeAccountId.trim() || undefined;
      p.stats.cooldownUntil = 0;
    }
    this.refreshProviderStatus(p);
    this.saveVault();
    return { ok: true, provider: this.toPublicView(p) };
  }

  public reorderProviders(orderedIds: string[]): { ok: boolean; error?: string } {
    if (!Array.isArray(orderedIds) || orderedIds.length === 0) {
      return { ok: false, error: "Provide an ordered array of provider IDs." };
    }
    let rank = 1;
    const assigned = new Set<string>();
    for (const id of orderedIds) {
      const p = this.providers.get(id);
      if (p && !assigned.has(id)) {
        p.priority = rank++;
        assigned.add(id);
      }
    }
    // Keep any omitted providers after the specified ones in their current order
    const rest = Array.from(this.providers.values())
      .filter((p) => !assigned.has(p.id))
      .sort((a, b) => a.priority - b.priority);
    for (const p of rest) {
      p.priority = rank++;
    }
    this.saveVault();
    return { ok: true };
  }

  // -------------------------------------------------------------------------
  // Multi-Key CRUD
  // -------------------------------------------------------------------------
  public addProviderKey(
    providerId: string,
    input: { label?: string; apiKey: string }
  ): { ok: boolean; error?: string; key?: PublicKeyView; provider?: PublicProviderView } {
    const p = this.providers.get(providerId);
    if (!p) return { ok: false, error: "Provider not found." };
    const val = (input.apiKey || "").trim();
    if (val.length < 6) return { ok: false, error: "API key looks too short." };
    const label = (input.label || `${p.name} Key ${p.keys.length + (this.getEnvKey(p) ? 2 : 1)}`)
      .trim()
      .slice(0, 40);
    const rec: ProviderApiKeyRecord = {
      id: `key-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      label,
      value: val,
      source: this.vaultDir ? "vault" : "runtime",
      enabled: true,
      addedAt: new Date(this.nowImpl()).toISOString(),
      dailyRequests: 0,
      dayKey: getDayKey(this.nowImpl()),
      totalRequests: 0,
      totalErrors: 0,
      rateLimitHits: 0,
      cooldownUntil: 0,
      lastUsedAt: null,
      lastErrorCode: null,
      lastErrorMessage: null,
    };
    p.keys.push(rec);
    p.stats.cooldownUntil = 0;
    this.refreshProviderStatus(p);
    this.saveVault();
    const view = this.toPublicView(p);
    return { ok: true, key: view.keys.find((k) => k.id === rec.id), provider: view };
  }

  public updateProviderKey(
    providerId: string,
    keyId: string,
    patch: { label?: string; enabled?: boolean; apiKey?: string }
  ): { ok: boolean; error?: string; provider?: PublicProviderView } {
    const p = this.providers.get(providerId);
    if (!p) return { ok: false, error: "Provider not found." };
    const k = p.keys.find((x) => x.id === keyId);
    if (!k) return { ok: false, error: "Saved key not found (environment keys are read-only)." };
    if (typeof patch.label === "string" && patch.label.trim()) {
      k.label = patch.label.trim().slice(0, 40);
    }
    if (typeof patch.enabled === "boolean") {
      k.enabled = patch.enabled;
    }
    if (typeof patch.apiKey === "string" && patch.apiKey.trim()) {
      if (patch.apiKey.trim().length < 6) return { ok: false, error: "Replacement key looks too short." };
      k.value = patch.apiKey.trim();
      k.cooldownUntil = 0;
      k.lastErrorCode = null;
      k.lastErrorMessage = null;
      p.stats.cooldownUntil = 0;
      p.modelCooldownUntil.clear();
    }
    this.refreshProviderStatus(p);
    this.saveVault();
    return { ok: true, provider: this.toPublicView(p) };
  }

  public deleteProviderKey(
    providerId: string,
    keyId: string
  ): { ok: boolean; error?: string; provider?: PublicProviderView } {
    const p = this.providers.get(providerId);
    if (!p) return { ok: false, error: "Provider not found." };
    const before = p.keys.length;
    p.keys = p.keys.filter((x) => x.id !== keyId);
    if (p.keys.length === before) {
      return { ok: false, error: "Saved key not found (environment keys cannot be deleted here)." };
    }
    this.refreshProviderStatus(p);
    this.saveVault();
    return { ok: true, provider: this.toPublicView(p) };
  }

  public removeCustomProvider(id: string): { ok: boolean; error?: string } {
    const p = this.providers.get(id);
    if (!p) return { ok: false, error: "Provider not found." };
    if (p.builtin) return { ok: false, error: "Built-in providers cannot be deleted; disable them instead." };
    this.providers.delete(id);
    this.saveVault();
    return { ok: true };
  }

  public clearFailoverLogs(): void {
    this.failoverLogs = [];
  }

  // -------------------------------------------------------------------------
  // Public Masked Snapshot (NEVER exposes full saved API keys!)
  // -------------------------------------------------------------------------
  private toPublicView(p: ProviderRecord): PublicProviderView {
    this.refreshProviderStatus(p);
    const now = this.nowImpl();
    const keyInfo = this.getPrimaryKeyDisplay(p);
    const elig = this.checkModelEligibility(p, p.model);
    const remSec = p.stats.cooldownUntil > now ? Math.ceil((p.stats.cooldownUntil - now) / 1000) : 0;
    const { cooldownUntil, ...restStats } = p.stats;

    const keys: PublicKeyView[] = [];
    const envVal = this.getEnvKey(p);
    if (envVal) {
      const envCool = p.envKeyCooldownUntil > now ? Math.ceil((p.envKeyCooldownUntil - now) / 1000) : 0;
      keys.push({
        id: "env",
        label: "Environment Key",
        source: "env",
        maskedKey: maskSecret(envVal),
        enabled: true,
        editable: false,
        status:
          envCool > 0
            ? p.envKeyStats.lastErrorCode === "auth_invalid"
              ? "auth_error"
              : "cooling_down"
            : "ready",
        dailyRequests: p.envKeyStats.dailyRequests,
        totalRequests: p.envKeyStats.totalRequests,
        totalErrors: p.envKeyStats.totalErrors,
        rateLimitHits: p.envKeyStats.rateLimitHits,
        cooldownRemainingSec: envCool,
        lastUsedAt: p.envKeyStats.lastUsedAt,
        lastErrorCode: p.envKeyStats.lastErrorCode,
        lastErrorMessage: p.envKeyStats.lastErrorMessage,
      });
    }
    for (const k of p.keys) {
      const coolSec = k.cooldownUntil > now ? Math.ceil((k.cooldownUntil - now) / 1000) : 0;
      keys.push({
        id: k.id,
        label: k.label,
        source: k.source,
        maskedKey: maskSecret(k.value),
        enabled: k.enabled,
        editable: true,
        status: !k.enabled
          ? "disabled"
          : coolSec > 0
          ? k.lastErrorCode === "auth_invalid"
            ? "auth_error"
            : "cooling_down"
          : "ready",
        dailyRequests: k.dailyRequests,
        totalRequests: k.totalRequests,
        totalErrors: k.totalErrors,
        rateLimitHits: k.rateLimitHits,
        cooldownRemainingSec: coolSec,
        lastUsedAt: k.lastUsedAt,
        lastErrorCode: k.lastErrorCode,
        lastErrorMessage: k.lastErrorMessage,
      });
    }

    const coolingModels = Array.from(p.modelCooldownUntil.entries())
      .filter(([, until]) => until > now)
      .map(([model, until]) => ({ model, remainingSec: Math.ceil((until - now) / 1000) }));

    return {
      id: p.id,
      templateId: p.templateId,
      name: p.name,
      kind: p.kind,
      builtin: p.builtin,
      enabled: p.enabled,
      priority: p.priority,
      endpoint: p.endpoint,
      model: p.model,
      fallbackModels: p.fallbackModels,
      modelClassification: elig.classification,
      modelVerificationReason: elig.reason,
      availableFreeModels: p.availableFreeModels,
      classification: p.costClassification,
      configured: this.isConfigured(p),
      credentialSource: keyInfo.source,
      maskedKey: maskSecret(keyInfo.value),
      keyCount: keys.length,
      activeKeyCount: keys.filter((k) => k.enabled).length,
      keys,
      maskedAccountId: p.accountIdEnvVar ? maskSecret(this.getAccountId(p)) : null,
      needsAccountId: Boolean(p.accountIdEnvVar),
      status: p.status,
      supportsMultimodal: p.supportsMultimodal,
      supportsTools: p.supportsTools,
      freeAllowanceNote: p.freeAllowanceNote,
      privacyNote: p.privacyNote,
      lastTestedAt: p.lastTestedAt,
      lastTestResult: p.lastTestResult,
      coolingModels,
      stats: {
        ...restStats,
        cooldownUntilIso: cooldownUntil > now ? new Date(cooldownUntil).toISOString() : null,
        cooldownRemainingSec: remSec,
      },
    };
  }

  public getStatusSnapshot() {
    const providers = Array.from(this.providers.values())
      .map((p) => this.toPublicView(p))
      .sort((a, b) => a.priority - b.priority);
    const operationalCount = providers.filter((p) => p.status === "operational").length;
    const configuredCount = providers.filter((p) => p.configured).length;
    const totalDailyRequests = providers.reduce((s, p) => s + p.stats.dailyRequests, 0);
    const activeProvider =
      providers.find((p) => p.id === this.activeProviderId && p.status === "operational")?.id ??
      providers.find((p) => p.status === "operational")?.id ??
      null;
    return {
      policy: this.getPolicy(),
      vaultPersistent: Boolean(this.vaultFile),
      catalog: PROVIDER_CATALOG,
      activeProviderId: activeProvider,
      activeProviderName: providers.find((p) => p.id === activeProvider)?.name ?? null,
      configuredCount,
      operationalCount,
      totalDailyRequests,
      providers,
      failoverLogs: this.failoverLogs.slice(0, 40),
    };
  }

  // -------------------------------------------------------------------------
  // Admin Authentication (fail-closed env passcode + constant-time verify)
  // -------------------------------------------------------------------------
  public getAdminAuthState(): {
    mode: "env_configured" | "setup_disabled";
  } {
    if (this.env.ANKITA_ADMIN_PASSCODE?.trim()) return { mode: "env_configured" };
    return { mode: "setup_disabled" };
  }

  private verifyPasswordOnly(password: string): boolean {
    const clean = (password || "").trim();
    if (!clean) return false;
    const envPass = this.env.ANKITA_ADMIN_PASSCODE?.trim();
    if (!envPass) return false;
    // Hash both sides to fixed SHA-256 digests so timingSafeEqual never leaks passcode length
    const a = crypto.createHash("sha256").update(clean, "utf8").digest();
    const b = crypto.createHash("sha256").update(envPass, "utf8").digest();
    return crypto.timingSafeEqual(a, b);
  }

  private issueToken(): string {
    const now = this.nowImpl();
    // Prune expired sessions and cap total concurrent admin tokens
    for (const [tok, exp] of this.adminSessions.entries()) {
      if (exp < now) this.adminSessions.delete(tok);
    }
    const MAX_ADMIN_SESSIONS = 20;
    while (this.adminSessions.size >= MAX_ADMIN_SESSIONS) {
      const oldest = this.adminSessions.keys().next().value;
      if (oldest === undefined) break;
      this.adminSessions.delete(oldest);
    }
    const token = crypto.randomBytes(32).toString("hex");
    this.adminSessions.set(token, now + 12 * 60 * 60 * 1000);
    return token;
  }

  /**
   * Fail-closed admin claim guard:
   * - Never allows unauthenticated first-caller takeover when ANKITA_ADMIN_PASSCODE is unset.
   * - Never allows overwriting ANKITA_ADMIN_PASSCODE or an existing claimed hash.
   */
  public claimAdminPassword(_password: string): {
    ok: boolean;
    statusCode?: number;
    token?: string;
    error?: string;
  } {
    const envPass = this.env.ANKITA_ADMIN_PASSCODE?.trim();
    if (!envPass) {
      return {
        ok: false,
        statusCode: 503,
        error: "Admin setup is disabled. Configure ANKITA_ADMIN_PASSCODE on the server first.",
      };
    }
    return {
      ok: false,
      statusCode: 403,
      error: "Admin claim is disabled. Sign in with the configured server admin passcode.",
    };
  }

  public loginAdmin(password: string): {
    ok: boolean;
    statusCode?: number;
    token?: string;
    error?: string;
  } {
    if (!this.env.ANKITA_ADMIN_PASSCODE?.trim()) {
      return {
        ok: false,
        statusCode: 503,
        error: "Admin authentication is disabled until ANKITA_ADMIN_PASSCODE is configured on the server.",
      };
    }
    return this.verifyPasswordOnly(password)
      ? { ok: true, token: this.issueToken() }
      : { ok: false, statusCode: 401, error: "Incorrect password." };
  }

  public verifyAdminToken(authHeader: string | undefined): boolean {
    if (!this.env.ANKITA_ADMIN_PASSCODE?.trim()) return false;
    if (!authHeader || !authHeader.startsWith("Bearer ")) return false;
    const token = authHeader.slice(7).trim();
    if (!/^[0-9a-f]{64}$/i.test(token)) return false;
    const exp = this.adminSessions.get(token);
    if (!exp) return false;
    if (exp < this.nowImpl()) {
      this.adminSessions.delete(token);
      return false;
    }
    return true;
  }

  public revokeAdminToken(authHeader: string | undefined): void {
    if (!authHeader || !authHeader.startsWith("Bearer ")) return;
    this.adminSessions.delete(authHeader.slice(7).trim());
  }
}
