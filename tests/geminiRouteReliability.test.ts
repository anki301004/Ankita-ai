import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import { ZeroCostApiManager } from "../src/server/apiManager.ts";
import {
  ModelOutputValidationError,
  formatGeminiRouteError,
  parseAndValidateFlashcards,
  parseAndValidateReflection,
  parseAndValidateTimetable,
  parseAndValidateVisionAnalysis,
  runGeminiModelsWithFallback,
  validateNonEmptyTextOutput,
} from "../src/server/geminiRouteReliability.ts";

const FLASHCARDS_VALID = JSON.stringify([
  { front: "What is Ohm's Law?", back: "V = I * R.", subject: "Physics" },
]);

const TIMETABLE_VALID = JSON.stringify([
  { time: "06:00 - 07:00", task: "Physics Optics", type: "Learn", minutes: 60 },
  { time: "07:00 - 07:15", task: "Water break", type: "Break", minutes: 15 },
]);

const REFLECTION_VALID = JSON.stringify({
  summary: "Strong focus on revision habits with one timing gap.",
  score: 82,
  strengths: ["Consistent Pomodoro usage", "Clear daily notes"],
  nextFocus: "Add a 15-minute evening recap.",
  rules: [
    {
      rule: "Keep chemistry summaries under 5 bullets.",
      category: "style",
      reason: "User prefers concise recall notes.",
      confidence: "high",
    },
  ],
  memories: [{ text: "Prefers Hinglish explanations.", category: "Preference" }],
  routineSuggestion: {
    include: true,
    name: "Evening Recap",
    description: "Short daily recap timer and note.",
    trigger: "9:00 PM",
    steps: [{ kind: "start_timer", value: "15", extra: "Recap" }],
  },
});

const VISION_VALID = JSON.stringify({
  summary: "A settings screen with a save button.",
  ocrText: "",
  detectedElements: [
    { label: "Save", kind: "button", region: "bottom-right", purpose: "Saves changes." },
  ],
  suggestedActions: ["Tap Save to apply settings."],
  containsSensitiveData: false,
  sensitiveNote: "No sensitive data detected.",
});

function makeCandidates(first = "gemini-3.5-flash-lite", second = "gemini-helium") {
  return [
    { model: first, thinkingLevel: "minimal" as const },
    { model: second, thinkingLevel: "low" as const },
  ];
}

test("primary succeeds directly without calling secondary", async () => {
  const called: string[] = [];
  const res = await runGeminiModelsWithFallback({
    routeName: "/api/flashcards/generate",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: () => false,
    recordModelCooldown: () => {
      throw new Error("should not record cooldown");
    },
    invoke: async (c) => {
      called.push(c.model);
      return FLASHCARDS_VALID;
    },
    validate: parseAndValidateFlashcards,
  });
  assert.deepEqual(called, ["gemini-3.5-flash-lite"]);
  assert.equal(res.model, "gemini-3.5-flash-lite");
  assert.equal(res.attempts, 1);
  assert.equal(res.data.length, 1);
});

test("primary timeout aborts signal, records cooldown, and falls back to secondary", async () => {
  const cooled: string[] = [];
  let primaryAborted = false;
  const res = await runGeminiModelsWithFallback({
    routeName: "/api/flashcards/generate",
    candidates: makeCandidates(),
    timeoutMs: 40,
    isModelCoolingDown: (m) => cooled.includes(m),
    recordModelCooldown: (m) => cooled.push(m),
    invoke: async (c, signal) => {
      if (c.model === "gemini-3.5-flash-lite") {
        signal.addEventListener("abort", () => {
          primaryAborted = true;
        });
        return new Promise<string>(() => {
          // Intentionally hung
        });
      }
      return FLASHCARDS_VALID;
    },
    validate: parseAndValidateFlashcards,
  });
  assert.equal(primaryAborted, true);
  assert.deepEqual(cooled, ["gemini-3.5-flash-lite"]);
  assert.equal(res.model, "gemini-helium");
  assert.equal(res.attempts, 2);
});

test("429/quota records cooldown and falls back; cooling primary is skipped on next call", async () => {
  const cooled = new Set<string>();
  const called: string[] = [];

  const first = await runGeminiModelsWithFallback({
    routeName: "/api/timetable/extract",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: (m) => cooled.has(m),
    recordModelCooldown: (m) => cooled.add(m),
    invoke: async (c) => {
      called.push(c.model);
      if (c.model === "gemini-3.5-flash-lite") {
        throw Object.assign(new Error("429 RESOURCE_EXHAUSTED quota exceeded"), { status: 429 });
      }
      return TIMETABLE_VALID;
    },
    validate: parseAndValidateTimetable,
  });
  assert.equal(first.model, "gemini-helium");
  assert.deepEqual(called, ["gemini-3.5-flash-lite", "gemini-helium"]);
  assert.equal(cooled.has("gemini-3.5-flash-lite"), true);

  called.length = 0;
  const second = await runGeminiModelsWithFallback({
    routeName: "/api/timetable/extract",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: (m) => cooled.has(m),
    recordModelCooldown: (m) => cooled.add(m),
    invoke: async (c) => {
      called.push(c.model);
      return TIMETABLE_VALID;
    },
    validate: parseAndValidateTimetable,
  });
  assert.equal(second.model, "gemini-helium");
  assert.deepEqual(called, ["gemini-helium"]);
});

test("all cooling candidates return 429 without invoking any model", async () => {
  let called = 0;
  await assert.rejects(
    () =>
      runGeminiModelsWithFallback({
        routeName: "/api/vision/analyze",
        candidates: makeCandidates("gemini-helium", "gemini-3.5-flash-lite"),
        timeoutMs: 500,
        isModelCoolingDown: () => true,
        recordModelCooldown: () => {},
        invoke: async () => {
          called += 1;
          return VISION_VALID;
        },
        validate: parseAndValidateVisionAnalysis,
      }),
    (err: unknown) => {
      const e = err as { httpStatus?: number; message?: string };
      return e.httpStatus === 429 && /cooling down/i.test(e.message || "");
    }
  );
  assert.equal(called, 0);
});

test("5xx and 404 model-unavailable fall back to secondary model", async () => {
  const cooled: string[] = [];
  const res503 = await runGeminiModelsWithFallback({
    routeName: "/api/flashcards/generate",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: () => false,
    recordModelCooldown: (m) => cooled.push(m),
    invoke: async (c) => {
      if (c.model === "gemini-3.5-flash-lite") {
        throw Object.assign(new Error("HTTP 503 Service Unavailable"), { status: 503 });
      }
      return FLASHCARDS_VALID;
    },
    validate: parseAndValidateFlashcards,
  });
  assert.equal(res503.model, "gemini-helium");
  assert.deepEqual(cooled, []);

  const cooled404: string[] = [];
  const res404 = await runGeminiModelsWithFallback({
    routeName: "/api/flashcards/generate",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: () => false,
    recordModelCooldown: (m) => cooled404.push(m),
    invoke: async (c) => {
      if (c.model === "gemini-3.5-flash-lite") {
        throw Object.assign(new Error("HTTP 404 model_not_found"), { status: 404 });
      }
      return FLASHCARDS_VALID;
    },
    validate: parseAndValidateFlashcards,
  });
  assert.equal(res404.model, "gemini-helium");
  assert.deepEqual(cooled404, ["gemini-3.5-flash-lite"]);
});

test("permanent client/auth errors (400, 401, 403) do NOT retry secondary model", async () => {
  for (const status of [400, 401, 403]) {
    const called: string[] = [];
    await assert.rejects(() =>
      runGeminiModelsWithFallback({
        routeName: "/api/flashcards/generate",
        candidates: makeCandidates(),
        timeoutMs: 500,
        isModelCoolingDown: () => false,
        recordModelCooldown: () => {},
        invoke: async (c) => {
          called.push(c.model);
          throw Object.assign(new Error(`HTTP ${status} permanent error`), { status });
        },
        validate: parseAndValidateFlashcards,
      })
    );
    assert.deepEqual(called, ["gemini-3.5-flash-lite"], `status ${status} must not retry`);
  }
});

test("malformed JSON or invalid nested reflection triggers secondary fallback", async () => {
  const cooled: string[] = [];
  const res = await runGeminiModelsWithFallback({
    routeName: "/api/evolve/reflect",
    candidates: makeCandidates(),
    timeoutMs: 500,
    isModelCoolingDown: () => false,
    recordModelCooldown: (m) => cooled.push(m),
    invoke: async (c) => {
      if (c.model === "gemini-3.5-flash-lite") {
        // Invalid score (< 50) & wrong rule category
        return JSON.stringify({ ...JSON.parse(REFLECTION_VALID), score: 12 });
      }
      return "```json\n" + REFLECTION_VALID + "\n```";
    },
    validate: parseAndValidateReflection,
  });
  assert.equal(res.model, "gemini-helium");
  assert.equal(res.data.score, 82);
  assert.deepEqual(cooled, []);
});

test("schema validators reject malformed payloads strictly", () => {
  assert.throws(() => parseAndValidateFlashcards("[]"), ModelOutputValidationError);
  assert.throws(() => parseAndValidateFlashcards("not-json"), ModelOutputValidationError);
  assert.throws(
    () => parseAndValidateFlashcards(JSON.stringify([{ front: "Q", back: "", subject: "Math" }])),
    ModelOutputValidationError
  );

  assert.throws(
    () =>
      parseAndValidateTimetable(
        JSON.stringify([{ time: "09:00", task: "Study", type: "Sleep", minutes: 30 }])
      ),
    ModelOutputValidationError
  );
  assert.throws(
    () =>
      parseAndValidateTimetable(
        JSON.stringify([{ time: "09:00", task: "Study", type: "Learn", minutes: 0 }])
      ),
    ModelOutputValidationError
  );

  const badRule = JSON.parse(REFLECTION_VALID);
  badRule.rules[0].category = "invalid";
  assert.throws(() => parseAndValidateReflection(JSON.stringify(badRule)), ModelOutputValidationError);

  const badStep = JSON.parse(REFLECTION_VALID);
  badStep.routineSuggestion.steps[0].kind = "delete_files";
  assert.throws(() => parseAndValidateReflection(JSON.stringify(badStep)), ModelOutputValidationError);

  const badVision = JSON.parse(VISION_VALID);
  badVision.detectedElements[0].kind = "modal";
  assert.throws(() => parseAndValidateVisionAnalysis(JSON.stringify(badVision)), ModelOutputValidationError);

  const validVision = parseAndValidateVisionAnalysis(VISION_VALID);
  assert.equal(validVision.ocrText, "");
  assert.equal(validVision.containsSensitiveData, false);

  assert.throws(() => validateNonEmptyTextOutput("   ", "document"), ModelOutputValidationError);
  assert.equal(validateNonEmptyTextOutput("  Summary text  ", "document"), "Summary text");
});

test("apiManager.executeText fails over gemini-3.5-flash-lite -> gemini-helium -> groq for summary & document", async () => {
  const attemptedModels: string[] = [];
  const enc = new TextEncoder();
  const mgr = new ZeroCostApiManager({
    env: {
      GEMINI_API_KEY: "AIzaFakeGeminiKey12345678901234567890",
      GROQ_API_KEY: "gsk_FakeGroqKey12345678901234567890",
    },
    retryBaseDelayMs: 1,
    fetchImpl: async () =>
      new Response(
        new ReadableStream({
          start(controller) {
            controller.enqueue(
              enc.encode(`data: ${JSON.stringify({ choices: [{ delta: { content: "Groq briefing" } }] })}\n\n`)
            );
            controller.enqueue(enc.encode("data: [DONE]\n\n"));
            controller.close();
          },
        }),
        { status: 200, headers: { "content-type": "text/event-stream" } }
      ),
  });

  const cooled = new Set<string>();
  const res = await mgr.executeText({
    taskType: "summary",
    systemInstruction: "You are Ankita's Reporting Agent.",
    messages: [{ role: "user", content: "Snapshot data" }],
    geminiExecutor: async ({ model }) => {
      if (cooled.has(model)) {
        throw new Error(`Model ${model} is temporarily cooling down; failing over.`);
      }
      attemptedModels.push(model);
      if (model === "gemini-3.5-flash-lite") {
        cooled.add(model);
        throw Object.assign(new Error("Gemini gemini-3.5-flash-lite timed out after 25s."), {
          name: "AbortError",
        });
      }
      cooled.add(model);
      throw Object.assign(new Error("429 RESOURCE_EXHAUSTED quota"), { status: 429 });
    },
  });

  assert.deepEqual(attemptedModels, ["gemini-3.5-flash-lite", "gemini-helium"]);
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "groq");
  assert.equal(res.text, "Groq briefing");
});

test("shared cooldown state syncs with apiManager coolingModels and resets", () => {
  let now = 1_700_000_000_000;
  const mgr = new ZeroCostApiManager({
    env: { GEMINI_API_KEY: "AIzaFakeGeminiKey12345678901234567890" },
    nowImpl: () => now,
  });

  const rec = mgr.recordGeminiModelFailure(
    "gemini-helium",
    Object.assign(new Error("429 RESOURCE_EXHAUSTED temporary rate limit"), { status: 429 })
  );
  assert.equal(rec.recorded, true);
  assert.equal(mgr.isGeminiModelCoolingDown("gemini-helium"), true);

  const geminiView = mgr.getStatusSnapshot().providers.find((p) => p.id === "gemini");
  assert.ok(geminiView);
  assert.equal(geminiView.coolingModels.some((c) => c.model === "gemini-helium"), true);

  // Provider key reset clears shared cooldown immediately
  const resetRes = mgr.updateProvider("gemini", {
    runtimeApiKey: "AIzaReplacementFakeKey123456789012345",
  });
  assert.equal(resetRes.ok, true);
  assert.equal(mgr.isGeminiModelCoolingDown("gemini-helium"), false);
  const afterReset = mgr.getStatusSnapshot().providers.find((p) => p.id === "gemini");
  assert.equal(afterReset?.coolingModels.length, 0);

  // Advance clock sanity check for automatic expiry
  mgr.recordGeminiModelFailure(
    "gemini-helium",
    Object.assign(new Error("429 temporary"), { status: 429 })
  );
  now += 61_000;
  assert.equal(mgr.isGeminiModelCoolingDown("gemini-helium"), false);
});

test("exact cooldown durations and non-rate-limit classification labels", () => {
  let now = 1_700_000_000_000;
  const mgr = new ZeroCostApiManager({
    env: { GEMINI_API_KEY: "AIzaFakeGeminiKey12345678901234567890" },
    nowImpl: () => now,
  });

  // Daily quota -> 10 minutes
  const quota = mgr.recordGeminiModelFailure(
    "m-quota",
    Object.assign(new Error("429 quota exceeded per day"), { status: 429 })
  );
  assert.equal(quota.recorded, true);
  assert.equal(quota.kind, "quota_exhausted");
  assert.equal(quota.cooldownMs, 10 * 60 * 1000);
  assert.equal(quota.label, "daily quota exceeded");

  // Shorter temporary 429 must NOT shorten an active 10m quota cooldown
  const shorter = mgr.recordGeminiModelFailure(
    "m-quota",
    Object.assign(new Error("429 temporary"), { status: 429 })
  );
  assert.equal(shorter.cooldownMs, 60 * 1000);
  now += 5 * 60 * 1000;
  assert.equal(mgr.isGeminiModelCoolingDown("m-quota"), true);
  now += 5 * 60 * 1000;
  assert.equal(mgr.isGeminiModelCoolingDown("m-quota"), false);

  // Temporary 429 -> 60 seconds
  const temp429 = mgr.recordGeminiModelFailure(
    "m-429",
    Object.assign(new Error("HTTP 429 Too Many Requests"), { status: 429 })
  );
  assert.equal(temp429.recorded, true);
  assert.equal(temp429.kind, "rate_limit");
  assert.equal(temp429.cooldownMs, 60 * 1000);
  assert.equal(temp429.label, "temporary rate limit (429)");

  // 404 model_unavailable -> 15 minutes (NOT logged as rate limit)
  const notFound = mgr.recordGeminiModelFailure(
    "m-404",
    Object.assign(new Error("HTTP 404 model_not_found"), { status: 404 })
  );
  assert.equal(notFound.recorded, true);
  assert.equal(notFound.kind, "model_unavailable");
  assert.equal(notFound.cooldownMs, 15 * 60 * 1000);
  assert.equal(notFound.label, "model unavailable (404)");
  assert.equal(/rate limit|quota/i.test(notFound.label), false);

  // Timeout -> 30 seconds (NOT logged as rate limit)
  const timeout = mgr.recordGeminiModelFailure(
    "m-timeout",
    Object.assign(new Error("Gemini m-timeout timed out after 25s."), {
      name: "AbortError",
      httpStatus: 504,
    })
  );
  assert.equal(timeout.recorded, true);
  assert.equal(timeout.kind, "timeout");
  assert.equal(timeout.cooldownMs, 30 * 1000);
  assert.equal(timeout.label, "request timeout");
  assert.equal(/rate limit|quota/i.test(timeout.label), false);

  // Permanent client errors (400, 401, 403, 422) never record cooldown
  for (const status of [400, 401, 403, 422]) {
    const perm = mgr.recordGeminiModelFailure(
      `m-${status}`,
      Object.assign(new Error(`HTTP ${status} client error`), { status })
    );
    assert.equal(perm.recorded, false, `status ${status} must not record cooldown`);
    assert.equal(perm.cooldownMs, 0);
    assert.equal(mgr.isGeminiModelCoolingDown(`m-${status}`), false);
  }
});

test("parseAndValidateReflection accepts extra: null and omits it cleanly", () => {
  const withNull = JSON.parse(REFLECTION_VALID);
  withNull.routineSuggestion.steps[0].extra = null;
  const parsed = parseAndValidateReflection(JSON.stringify(withNull));
  assert.equal("extra" in parsed.routineSuggestion.steps[0], false);

  const withInvalid = JSON.parse(REFLECTION_VALID);
  withInvalid.routineSuggestion.steps[0].extra = 123;
  assert.throws(
    () => parseAndValidateReflection(JSON.stringify(withInvalid)),
    ModelOutputValidationError
  );
});

test("formatGeminiRouteError enforces explicit HTTP status precedence over incidental 403 text", () => {
  const opts = {
    hasAnyProvider: true,
    fallbackCount: 1,
    isRateLimit: (e: unknown) => /429|quota|resource_exhausted/i.test(String(e)),
  };

  assert.equal(
    formatGeminiRouteError(Object.assign(new Error("Bad input code 403"), { httpStatus: 400 }), opts).status,
    400
  );
  assert.equal(
    formatGeminiRouteError(Object.assign(new Error("Unprocessable ref 403"), { httpStatus: 422 }), opts).status,
    422
  );
  assert.equal(
    formatGeminiRouteError(Object.assign(new Error("Rate limited node-403"), { httpStatus: 429 }), opts).status,
    429
  );
  assert.equal(
    formatGeminiRouteError(Object.assign(new Error("Upstream timed out port 403"), { httpStatus: 504 }), opts).status,
    504
  );
  assert.equal(
    formatGeminiRouteError(new ModelOutputValidationError("Bad JSON near byte 403"), opts).status,
    502
  );
  assert.equal(
    formatGeminiRouteError(Object.assign(new Error("Forbidden"), { httpStatus: 403 }), opts).status,
    403
  );
  assert.equal(
    formatGeminiRouteError(new Error("Something broke"), { ...opts, hasAnyProvider: false }).status,
    503
  );
});

test("concurrent requests share cooldown state and reject with 429 when all models cool", async () => {
  const mgr = new ZeroCostApiManager({
    env: { GEMINI_API_KEY: "AIzaFakeGeminiKey12345678901234567890" },
  });
  mgr.recordGeminiModelFailure(
    "gemini-3.5-flash-lite",
    Object.assign(new Error("HTTP 429 temporary"), { status: 429 })
  );

  const calls: string[] = [];
  const results = await Promise.all(
    [1, 2, 3].map(() =>
      runGeminiModelsWithFallback({
        routeName: "/api/flashcards/generate",
        candidates: makeCandidates(),
        timeoutMs: 500,
        isModelCoolingDown: (m) => mgr.isGeminiModelCoolingDown(m),
        recordModelCooldown: (m, e) => {
          mgr.recordGeminiModelFailure(m, e);
        },
        invoke: async (c) => {
          calls.push(c.model);
          return FLASHCARDS_VALID;
        },
        validate: parseAndValidateFlashcards,
      })
    )
  );
  assert.deepEqual(calls, ["gemini-helium", "gemini-helium", "gemini-helium"]);
  assert.equal(results.every((r) => r.model === "gemini-helium"), true);

  // Now cool down the secondary model too — concurrent calls must all fail with 429
  mgr.recordGeminiModelFailure(
    "gemini-helium",
    Object.assign(new Error("HTTP 429 temporary"), { status: 429 })
  );
  const settled = await Promise.allSettled(
    [1, 2].map(() =>
      runGeminiModelsWithFallback({
        routeName: "/api/flashcards/generate",
        candidates: makeCandidates(),
        timeoutMs: 500,
        isModelCoolingDown: (m) => mgr.isGeminiModelCoolingDown(m),
        recordModelCooldown: (m, e) => {
          mgr.recordGeminiModelFailure(m, e);
        },
        invoke: async () => FLASHCARDS_VALID,
        validate: parseAndValidateFlashcards,
      })
    )
  );
  for (const s of settled) {
    assert.equal(s.status, "rejected");
    assert.equal((s.reason as { httpStatus?: number }).httpStatus, 429);
  }
});

test("route error log redaction strips API keys and vault secrets across all 6 routes", () => {
  const secretKey = "AIzaTestGeminiSecretKey98765432109876";
  const customSecret = "vault_custom_secret_token_xyz_123";
  const mgr = new ZeroCostApiManager({
    env: { GEMINI_API_KEY: secretKey },
  });
  mgr.addProviderKey("gemini", { label: "Vault", apiKey: customSecret });

  const redacted = mgr.redactErrorText(
    new Error(
      `Request failed with HTTP 503 using key=${secretKey} Bearer ${customSecret} and token=${customSecret}`
    )
  );
  assert.equal(redacted.includes(secretKey), false);
  assert.equal(redacted.includes(customSecret), false);
  assert.equal(redacted.includes("HTTP 503"), true);

  const serverSrc = fs.readFileSync("server.ts", "utf8");
  for (const label of [
    'console.error("Flashcard generation error:", apiManager.redactErrorText(err));',
    'console.error("Timetable extraction error:", apiManager.redactErrorText(err));',
    'console.error("Self-improvement reflect error:", apiManager.redactErrorText(err));',
    'console.error("Vision analyze error:", apiManager.redactErrorText(err));',
    'console.error("Document analyze error:", apiManager.redactErrorText(err));',
    'console.error("Report synthesis error:", apiManager.redactErrorText(err));',
  ]) {
    assert.equal(serverSrc.includes(label), true, `Missing redacted logger: ${label}`);
  }
  assert.equal(serverSrc.includes("const modelCooldownUntil = new Map"), false);
});

