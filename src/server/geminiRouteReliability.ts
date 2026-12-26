import { classifyProviderError } from "./apiManager.ts";

// ============================================================================
// ANKITA AI — Shared Gemini Route Reliability & Schema Validation Helpers
// Reuses classifyProviderError from apiManager.ts so non-chat Gemini routes
// share bounded timeouts, cooldown skipping, cancellation, fallback, and strict
// runtime validation without duplicating provider classification logic.
// ============================================================================

export type GeminiThinkingLevel = "minimal" | "low";

export interface GeminiModelCandidate {
  model: string;
  thinkingLevel: GeminiThinkingLevel;
}

export interface RouteFallbackOptions<T> {
  routeName: string;
  candidates: readonly GeminiModelCandidate[];
  timeoutMs: number;
  parentSignal?: AbortSignal;
  isModelCoolingDown: (model: string) => boolean;
  recordModelCooldown: (model: string, err: unknown) => void;
  invoke: (
    candidate: GeminiModelCandidate,
    signal: AbortSignal,
    timeoutMs: number
  ) => Promise<string>;
  validate: (rawText: string) => T;
}

export interface RouteFallbackResult<T> {
  data: T;
  model: string;
  attempts: number;
}

export class ModelOutputValidationError extends Error {
  public readonly code = "invalid_model_output";
  public readonly httpStatus = 502;

  constructor(message: string) {
    super(message);
    this.name = "ModelOutputValidationError";
  }
}

export function createTimeoutError(model: string, timeoutMs: number): Error {
  const secs = Math.max(1, Math.round(timeoutMs / 1000));
  return Object.assign(new Error(`Gemini ${model} timed out after ${secs}s.`), {
    name: "AbortError",
    httpStatus: 504,
  });
}

function createAllCoolingError(routeName: string): Error {
  return Object.assign(
    new Error(`All Gemini models are temporarily cooling down for ${routeName}. Please retry shortly.`),
    { httpStatus: 429 }
  );
}

function isPermanentClientError(err: unknown): boolean {
  const classified = classifyProviderError(err);
  if (
    classified.kind === "auth_invalid" ||
    classified.kind === "permission_denied" ||
    classified.kind === "billing_required"
  ) {
    return true;
  }
  return classified.httpStatus === 400 || classified.httpStatus === 422;
}

export async function runWithBoundedTimeout<T>(opts: {
  model: string;
  timeoutMs: number;
  parentSignal?: AbortSignal;
  task: (signal: AbortSignal) => Promise<T>;
  onTimeoutOrError?: (err: unknown, timedOut: boolean) => void;
}): Promise<T> {
  const controller = new AbortController();
  let timedOut = false;
  let timerId: ReturnType<typeof setTimeout> | null = null;

  const onParentAbort = () => {
    controller.abort(opts.parentSignal?.reason ?? new Error("Client disconnected."));
  };
  if (opts.parentSignal) {
    if (opts.parentSignal.aborted) {
      onParentAbort();
    } else {
      opts.parentSignal.addEventListener("abort", onParentAbort, { once: true });
    }
  }

  const timeoutPromise = new Promise<never>((_resolve, reject) => {
    timerId = setTimeout(() => {
      timedOut = true;
      const timeoutErr = createTimeoutError(opts.model, opts.timeoutMs);
      controller.abort(timeoutErr);
      reject(timeoutErr);
    }, opts.timeoutMs);
  });

  try {
    return await Promise.race([opts.task(controller.signal), timeoutPromise]);
  } catch (err) {
    const effectiveErr = timedOut ? createTimeoutError(opts.model, opts.timeoutMs) : err;
    opts.onTimeoutOrError?.(effectiveErr, timedOut);
    throw effectiveErr;
  } finally {
    if (timerId !== null) {
      clearTimeout(timerId);
      timerId = null;
    }
    opts.parentSignal?.removeEventListener("abort", onParentAbort);
  }
}

export async function runGeminiModelsWithFallback<T>(
  opts: RouteFallbackOptions<T>
): Promise<RouteFallbackResult<T>> {
  let attempts = 0;
  let lastErr: unknown = null;
  let skippedForCooldown = 0;

  for (const candidate of opts.candidates) {
    if (opts.parentSignal?.aborted) {
      throw Object.assign(new Error("Request aborted by client."), { httpStatus: 499 });
    }
    if (opts.isModelCoolingDown(candidate.model)) {
      skippedForCooldown += 1;
      continue;
    }

    attempts += 1;
    let rawText: string;
    try {
      rawText = await runWithBoundedTimeout({
        model: candidate.model,
        timeoutMs: opts.timeoutMs,
        parentSignal: opts.parentSignal,
        task: (signal) => opts.invoke(candidate, signal, opts.timeoutMs),
        onTimeoutOrError: (err, timedOut) => {
          const classified = classifyProviderError(err);
          if (
            timedOut ||
            classified.kind === "timeout" ||
            classified.kind === "rate_limit" ||
            classified.kind === "quota_exhausted" ||
            classified.kind === "model_unavailable"
          ) {
            opts.recordModelCooldown(candidate.model, timedOut ? createTimeoutError(candidate.model, opts.timeoutMs) : err);
          }
        },
      });
    } catch (err) {
      if (opts.parentSignal?.aborted) throw err;
      if (isPermanentClientError(err)) throw err;
      lastErr = err;
      continue;
    }

    try {
      const data = opts.validate(rawText);
      return { data, model: candidate.model, attempts };
    } catch (validationErr) {
      lastErr =
        validationErr instanceof ModelOutputValidationError
          ? validationErr
          : new ModelOutputValidationError(
              validationErr instanceof Error ? validationErr.message : "Invalid structured model output."
            );
      continue;
    }
  }

  if (attempts === 0 && skippedForCooldown > 0) {
    throw createAllCoolingError(opts.routeName);
  }
  throw lastErr ?? new Error(`No Gemini model succeeded for ${opts.routeName}.`);
}

// ---------------------------------------------------------------------------
// Defensive JSON Parsing & Strict Route Schema Validators
// ---------------------------------------------------------------------------

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function asNonEmptyString(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function stripMarkdownJsonFence(rawText: string): string {
  const trimmed = rawText.trim();
  const match = trimmed.match(/^```(?:json)?\s*([\s\S]*?)\s*```$/i);
  return match ? match[1].trim() : trimmed;
}

export function parseJsonStrict(rawText: string, label: string): unknown {
  if (typeof rawText !== "string" || !rawText.trim()) {
    throw new ModelOutputValidationError(`Empty ${label} response from model.`);
  }
  const cleaned = stripMarkdownJsonFence(rawText);
  try {
    return JSON.parse(cleaned);
  } catch {
    throw new ModelOutputValidationError(`Malformed JSON in ${label} response.`);
  }
}

export interface ValidatedFlashcard {
  front: string;
  back: string;
  subject: string;
}

export function parseAndValidateFlashcards(rawText: string): ValidatedFlashcard[] {
  const parsed = parseJsonStrict(rawText, "flashcards");
  if (!Array.isArray(parsed) || parsed.length === 0) {
    throw new ModelOutputValidationError("Flashcards response must be a non-empty JSON array.");
  }
  const out: ValidatedFlashcard[] = [];
  for (let i = 0; i < parsed.length; i++) {
    const item = parsed[i];
    if (!isPlainObject(item)) {
      throw new ModelOutputValidationError(`Flashcard at index ${i} is not an object.`);
    }
    const front = asNonEmptyString(item.front);
    const back = asNonEmptyString(item.back);
    const subject = asNonEmptyString(item.subject);
    if (!front || !back || !subject) {
      throw new ModelOutputValidationError(
        `Flashcard at index ${i} is missing required non-empty front, back, or subject.`
      );
    }
    out.push({ front, back, subject });
  }
  return out;
}

export const TIMETABLE_BLOCK_TYPES = ["Learn", "Practice", "Revise", "Break"] as const;
export type TimetableBlockType = (typeof TIMETABLE_BLOCK_TYPES)[number];

export interface ValidatedTimetableBlock {
  time: string;
  task: string;
  type: TimetableBlockType;
  minutes: number;
}

export function parseAndValidateTimetable(rawText: string): ValidatedTimetableBlock[] {
  const parsed = parseJsonStrict(rawText, "timetable");
  if (!Array.isArray(parsed) || parsed.length === 0) {
    throw new ModelOutputValidationError("Timetable response must be a non-empty JSON array.");
  }
  const out: ValidatedTimetableBlock[] = [];
  for (let i = 0; i < parsed.length; i++) {
    const item = parsed[i];
    if (!isPlainObject(item)) {
      throw new ModelOutputValidationError(`Timetable block at index ${i} is not an object.`);
    }
    const time = asNonEmptyString(item.time);
    const task = asNonEmptyString(item.task);
    const type = item.type;
    const minutes = item.minutes;
    if (
      !time ||
      !task ||
      typeof type !== "string" ||
      !(TIMETABLE_BLOCK_TYPES as readonly string[]).includes(type) ||
      typeof minutes !== "number" ||
      !Number.isInteger(minutes) ||
      minutes <= 0 ||
      minutes > 1440
    ) {
      throw new ModelOutputValidationError(
        `Timetable block at index ${i} failed schema validation.`
      );
    }
    out.push({ time, task, type: type as TimetableBlockType, minutes });
  }
  return out;
}

const RULE_CATEGORIES = ["style", "workflow", "knowledge", "habit", "safety"] as const;
const RULE_CONFIDENCES = ["high", "medium"] as const;
const MEMORY_CATEGORIES = ["Profile", "Preference", "Goal", "Fact"] as const;
const ROUTINE_STEP_KINDS = [
  "start_timer",
  "add_note",
  "set_alarm",
  "set_low_data",
  "set_theme",
  "navigate_tab",
] as const;

export interface ValidatedReflection {
  summary: string;
  score: number;
  strengths: string[];
  nextFocus: string;
  rules: Array<{
    rule: string;
    category: (typeof RULE_CATEGORIES)[number];
    reason: string;
    confidence: (typeof RULE_CONFIDENCES)[number];
  }>;
  memories: Array<{
    text: string;
    category: (typeof MEMORY_CATEGORIES)[number];
  }>;
  routineSuggestion: {
    include: boolean;
    name: string;
    description: string;
    trigger: string;
    steps: Array<{
      kind: (typeof ROUTINE_STEP_KINDS)[number];
      value: string;
      extra?: string;
    }>;
  };
}

export function parseAndValidateReflection(rawText: string): ValidatedReflection {
  const parsed = parseJsonStrict(rawText, "reflection");
  if (!isPlainObject(parsed)) {
    throw new ModelOutputValidationError("Reflection response must be a JSON object.");
  }
  const summary = asNonEmptyString(parsed.summary);
  const nextFocus = asNonEmptyString(parsed.nextFocus);
  const score = parsed.score;
  if (
    !summary ||
    !nextFocus ||
    typeof score !== "number" ||
    !Number.isInteger(score) ||
    score < 50 ||
    score > 99
  ) {
    throw new ModelOutputValidationError("Reflection missing valid summary, nextFocus, or score (50-99).");
  }
  if (!Array.isArray(parsed.strengths)) {
    throw new ModelOutputValidationError("Reflection strengths must be an array.");
  }
  const strengths: string[] = [];
  for (const s of parsed.strengths) {
    const val = asNonEmptyString(s);
    if (!val) throw new ModelOutputValidationError("Reflection strength must be a non-empty string.");
    strengths.push(val);
  }
  if (!Array.isArray(parsed.rules)) {
    throw new ModelOutputValidationError("Reflection rules must be an array.");
  }
  const rules: ValidatedReflection["rules"] = [];
  for (let i = 0; i < parsed.rules.length; i++) {
    const item = parsed.rules[i];
    if (!isPlainObject(item)) {
      throw new ModelOutputValidationError(`Reflection rule ${i} is not an object.`);
    }
    const rule = asNonEmptyString(item.rule);
    const reason = asNonEmptyString(item.reason);
    if (
      !rule ||
      !reason ||
      typeof item.category !== "string" ||
      !(RULE_CATEGORIES as readonly string[]).includes(item.category) ||
      typeof item.confidence !== "string" ||
      !(RULE_CONFIDENCES as readonly string[]).includes(item.confidence)
    ) {
      throw new ModelOutputValidationError(`Reflection rule ${i} failed schema validation.`);
    }
    rules.push({
      rule,
      reason,
      category: item.category as ValidatedReflection["rules"][number]["category"],
      confidence: item.confidence as ValidatedReflection["rules"][number]["confidence"],
    });
  }
  if (!Array.isArray(parsed.memories)) {
    throw new ModelOutputValidationError("Reflection memories must be an array.");
  }
  const memories: ValidatedReflection["memories"] = [];
  for (let i = 0; i < parsed.memories.length; i++) {
    const item = parsed.memories[i];
    if (!isPlainObject(item)) {
      throw new ModelOutputValidationError(`Reflection memory ${i} is not an object.`);
    }
    const text = asNonEmptyString(item.text);
    if (
      !text ||
      typeof item.category !== "string" ||
      !(MEMORY_CATEGORIES as readonly string[]).includes(item.category)
    ) {
      throw new ModelOutputValidationError(`Reflection memory ${i} failed schema validation.`);
    }
    memories.push({
      text,
      category: item.category as ValidatedReflection["memories"][number]["category"],
    });
  }
  if (!isPlainObject(parsed.routineSuggestion)) {
    throw new ModelOutputValidationError("Reflection routineSuggestion must be an object.");
  }
  const rs = parsed.routineSuggestion;
  if (
    typeof rs.include !== "boolean" ||
    typeof rs.name !== "string" ||
    typeof rs.description !== "string" ||
    typeof rs.trigger !== "string" ||
    !Array.isArray(rs.steps)
  ) {
    throw new ModelOutputValidationError("Reflection routineSuggestion failed schema validation.");
  }
  const steps: ValidatedReflection["routineSuggestion"]["steps"] = [];
  for (let i = 0; i < rs.steps.length; i++) {
    const step = rs.steps[i];
    if (!isPlainObject(step)) {
      throw new ModelOutputValidationError(`Reflection routine step ${i} is not an object.`);
    }
    if (
      typeof step.kind !== "string" ||
      !(ROUTINE_STEP_KINDS as readonly string[]).includes(step.kind) ||
      typeof step.value !== "string" ||
      (step.extra !== undefined && step.extra !== null && typeof step.extra !== "string")
    ) {
      throw new ModelOutputValidationError(`Reflection routine step ${i} failed schema validation.`);
    }
    steps.push({
      kind: step.kind as ValidatedReflection["routineSuggestion"]["steps"][number]["kind"],
      value: step.value,
      ...(typeof step.extra === "string" ? { extra: step.extra } : {}),
    });
  }
  return {
    summary,
    score,
    strengths,
    nextFocus,
    rules,
    memories,
    routineSuggestion: {
      include: rs.include,
      name: rs.name,
      description: rs.description,
      trigger: rs.trigger,
      steps,
    },
  };
}

const VISION_ELEMENT_KINDS = ["button", "input", "link", "menu", "text", "card", "alert"] as const;

export interface ValidatedVisionAnalysis {
  summary: string;
  ocrText: string;
  detectedElements: Array<{
    label: string;
    kind: (typeof VISION_ELEMENT_KINDS)[number];
    region: string;
    purpose: string;
  }>;
  suggestedActions: string[];
  containsSensitiveData: boolean;
  sensitiveNote: string;
}

export function parseAndValidateVisionAnalysis(rawText: string): ValidatedVisionAnalysis {
  const parsed = parseJsonStrict(rawText, "vision");
  if (!isPlainObject(parsed)) {
    throw new ModelOutputValidationError("Vision response must be a JSON object.");
  }
  const summary = asNonEmptyString(parsed.summary);
  if (
    !summary ||
    typeof parsed.ocrText !== "string" ||
    !Array.isArray(parsed.detectedElements) ||
    !Array.isArray(parsed.suggestedActions) ||
    typeof parsed.containsSensitiveData !== "boolean" ||
    typeof parsed.sensitiveNote !== "string"
  ) {
    throw new ModelOutputValidationError("Vision response missing required fields.");
  }
  const detectedElements: ValidatedVisionAnalysis["detectedElements"] = [];
  for (let i = 0; i < parsed.detectedElements.length; i++) {
    const el = parsed.detectedElements[i];
    if (!isPlainObject(el)) {
      throw new ModelOutputValidationError(`Vision detectedElement ${i} is not an object.`);
    }
    if (
      typeof el.label !== "string" ||
      typeof el.kind !== "string" ||
      !(VISION_ELEMENT_KINDS as readonly string[]).includes(el.kind) ||
      typeof el.region !== "string" ||
      typeof el.purpose !== "string"
    ) {
      throw new ModelOutputValidationError(`Vision detectedElement ${i} failed schema validation.`);
    }
    detectedElements.push({
      label: el.label,
      kind: el.kind as ValidatedVisionAnalysis["detectedElements"][number]["kind"],
      region: el.region,
      purpose: el.purpose,
    });
  }
  const suggestedActions: string[] = [];
  for (const action of parsed.suggestedActions) {
    if (typeof action !== "string") {
      throw new ModelOutputValidationError("Vision suggestedActions must contain only strings.");
    }
    suggestedActions.push(action);
  }
  return {
    summary,
    ocrText: parsed.ocrText,
    detectedElements,
    suggestedActions,
    containsSensitiveData: parsed.containsSensitiveData,
    sensitiveNote: parsed.sensitiveNote,
  };
}

export function validateNonEmptyTextOutput(rawText: string, label: string): string {
  if (typeof rawText !== "string" || !rawText.trim()) {
    throw new ModelOutputValidationError(`Empty ${label} response from model.`);
  }
  return rawText.trim();
}

export function formatGeminiRouteError(
  err: unknown,
  opts: {
    hasAnyProvider: boolean;
    fallbackCount: number;
    isRateLimit: (e: unknown) => boolean;
  }
): { status: number; message: string } {
  const errObj = err as { httpStatus?: number; status?: number; code?: string } | null;
  const raw = err instanceof Error ? err.message : String(err);
  const lower = raw.toLowerCase();
  const explicitStatus =
    typeof errObj?.httpStatus === "number"
      ? errObj.httpStatus
      : typeof errObj?.status === "number"
      ? errObj.status
      : null;

  if (!opts.hasAnyProvider) {
    return {
      status: 503,
      message: "No AI provider key is configured. Please check the Settings > Secrets panel.",
    };
  }
  if (err instanceof ModelOutputValidationError || errObj?.code === "invalid_model_output") {
    return {
      status: 502,
      message: "The AI returned an unexpected response format. Please try again.",
    };
  }
  // Check explicit HTTP statuses BEFORE substring matching so an incidental "403" cannot override them.
  if (explicitStatus === 400 || explicitStatus === 422) {
    return {
      status: explicitStatus,
      message: "The AI provider could not process this request format.",
    };
  }
  if (explicitStatus === 429) {
    const failoverHint =
      opts.fallbackCount > 0
        ? "All configured providers are currently rate-limited."
        : "To enable automatic failover across providers, you can add optional free GROQ_API_KEY or OPENROUTER_API_KEY secrets in Settings > Secrets.";
    return {
      status: 429,
      message: `Free-tier rate limit or quota reached right now. ${failoverHint} Wait a few seconds and retry (offline commands like \`timer\`, \`calc\`, \`note\`, \`call\`, and \`open\` keep working).`,
    };
  }
  if (explicitStatus === 504 || explicitStatus === 408) {
    return {
      status: 504,
      message: "The AI request timed out. Please retry shortly.",
    };
  }
  if (explicitStatus === 403 || explicitStatus === 401) {
    return {
      status: 403,
      message: "Unable to access the configured AI provider. Please verify your API keys in Settings > Secrets.",
    };
  }
  if (explicitStatus === 404) {
    return {
      status: 404,
      message: "Configured AI model was not found. Please try again later.",
    };
  }
  if (lower.includes("temporarily cooling down") || opts.isRateLimit(err)) {
    const failoverHint =
      opts.fallbackCount > 0
        ? "All configured providers are currently rate-limited."
        : "To enable automatic failover across providers, you can add optional free GROQ_API_KEY or OPENROUTER_API_KEY secrets in Settings > Secrets.";
    return {
      status: 429,
      message: `Free-tier rate limit or quota reached right now. ${failoverHint} Wait a few seconds and retry (offline commands like \`timer\`, \`calc\`, \`note\`, \`call\`, and \`open\` keep working).`,
    };
  }
  if (lower.includes("timed out")) {
    return {
      status: 504,
      message: "The AI request timed out. Please retry shortly.",
    };
  }
  if (lower.includes("api_key_invalid") || lower.includes("permission_denied") || lower.includes("403")) {
    return {
      status: 403,
      message: "Unable to access the configured AI provider. Please verify your API keys in Settings > Secrets.",
    };
  }
  if (lower.includes("not_found") || lower.includes("404")) {
    return {
      status: 404,
      message: "Configured AI model was not found. Please try again later.",
    };
  }
  return {
    status: 500,
    message: "Something went wrong reaching Ankita. Please check your internet and try again.",
  };
}
