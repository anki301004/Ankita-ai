import test from "node:test";
import assert from "node:assert/strict";
import os from "os";
import path from "path";
import fs from "fs";
import {
  ZeroCostApiManager,
  ZERO_COST_POLICY,
  PROVIDER_CATALOG,
  parseRetryAfterMs,
  redactSecrets,
  maskSecret,
  isValidPublicHttpsEndpoint,
} from "../src/server/apiManager.ts";

function makeSseResponse(chunks: string[], headers: Record<string, string> = {}): Response {
  const enc = new TextEncoder();
  const body = new ReadableStream({
    start(controller) {
      for (const c of chunks) {
        controller.enqueue(
          enc.encode(`data: ${JSON.stringify({ choices: [{ delta: { content: c } }] })}\n\n`)
        );
      }
      controller.enqueue(enc.encode("data: [DONE]\n\n"));
      controller.close();
    },
  });
  return new Response(body, {
    status: 200,
    headers: { "content-type": "text/event-stream", ...headers },
  });
}

function fullEnv() {
  return {
    GEMINI_API_KEY: "AIzaFakeGeminiKey12345678901234567890",
    GROQ_API_KEY: "gsk_FakeGroqKey12345678901234567890",
    OPENROUTER_API_KEY: "sk-or-v1-FakeOpenRouter1234567890123456",
    CLOUDFLARE_ACCOUNT_ID: "cf_acc_12345678",
    CLOUDFLARE_API_TOKEN: "cf_tok_123456789012345678",
  };
}

test("1. Gemini primary succeeds directly with zero failover", async () => {
  const mgr = new ZeroCostApiManager({ env: fullEnv(), retryBaseDelayMs: 1 });
  let output = "";
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "You are Ankita.",
    messages: [{ role: "user", content: "Hello" }],
    signal: new AbortController().signal,
    onDelta: (t) => (output += t),
    geminiExecutor: async ({ onDelta }) => {
      onDelta("Hi from Gemini!");
      return { emittedAny: true };
    },
  });
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "gemini");
  assert.equal(output, "Hi from Gemini!");
  assert.equal(res.failoverEvents.length, 0);
});

test("2 & 3. Gemini 429 quota exhaustion automatically switches to Groq", async () => {
  const calls: string[] = [];
  const fetchMock: typeof fetch = async (input) => {
    calls.push(String(input));
    return makeSseResponse(["Reply from ", "Groq Free!"], {
      "x-ratelimit-remaining-requests": "29",
      "x-ratelimit-limit-requests": "30",
    });
  };
  const mgr = new ZeroCostApiManager({ env: fullEnv(), fetchImpl: fetchMock, retryBaseDelayMs: 1 });
  let output = "";
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "You are Ankita.",
    messages: [{ role: "user", content: "Status?" }],
    signal: new AbortController().signal,
    onDelta: (t) => (output += t),
    geminiExecutor: async () => {
      throw Object.assign(new Error("429 Rate limit exceeded (limit: 20 requests per day)"), {
        httpStatus: 429,
      });
    },
  });
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "groq");
  assert.equal(output, "Reply from Groq Free!");
  assert.ok(calls[0].includes("api.groq.com"));
  const snap = mgr.getStatusSnapshot();
  const groq = snap.providers.find((p) => p.id === "groq")!;
  assert.equal(groq.stats.providerRemainingRequests, 29);
  assert.equal(groq.stats.providerLimitRequests, 30);
});

test("4 & 5. Groq 503 transient failure retries once then fails over to OpenRouter Free", async () => {
  let groqCalls = 0;
  let orBody = "";
  const fetchMock: typeof fetch = async (input, init) => {
    const url = String(input);
    if (url.includes("api.groq.com")) {
      groqCalls += 1;
      return new Response("Service unavailable", { status: 503 });
    }
    if (url.includes("openrouter.ai")) {
      orBody = String(init?.body || "");
      return makeSseResponse(["Answer from OpenRouter Free"]);
    }
    return new Response("Unexpected", { status: 500 });
  };
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: fetchMock,
    maxTransientRetries: 1,
    retryBaseDelayMs: 1,
  });
  let output = "";
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "System rule X",
    messages: [{ role: "user", content: "Question" }],
    signal: new AbortController().signal,
    onDelta: (t) => (output += t),
    geminiExecutor: async () => {
      throw Object.assign(new Error("429 quota exceeded"), { httpStatus: 429 });
    },
  });
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "openrouter");
  assert.ok(groqCalls >= 2, "Groq should retry transient 503 with backoff");
  assert.ok(orBody.includes("openrouter/free") || orBody.includes(":free"));
  assert.equal(output, "Answer from OpenRouter Free");
});

test("6. Cloudflare Workers AI acts as Priority 4 backup", async () => {
  let cfCalled = false;
  const fetchMock: typeof fetch = async (input) => {
    const url = String(input);
    if (url.includes("api.groq.com")) return new Response("Rate limit", { status: 429 });
    if (url.includes("openrouter.ai")) return new Response("Rate limit", { status: 429 });
    if (url.includes("api.cloudflare.com")) {
      cfCalled = true;
      return makeSseResponse(["Hello from Cloudflare Workers AI"]);
    }
    return new Response("Err", { status: 500 });
  };
  const mgr = new ZeroCostApiManager({ env: fullEnv(), fetchImpl: fetchMock, retryBaseDelayMs: 1 });
  let output = "";
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Be concise.",
    messages: [{ role: "user", content: "Test CF" }],
    signal: new AbortController().signal,
    onDelta: (t) => (output += t),
    geminiExecutor: async () => {
      throw Object.assign(new Error("429"), { httpStatus: 429 });
    },
  });
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "cloudflare");
  assert.equal(cfCalled, true);
  assert.equal(output, "Hello from Cloudflare Workers AI");
});

test("7. All providers unavailable pauses gracefully with friendly zero-cost notice", async () => {
  const fetchMock: typeof fetch = async () => new Response("Too many requests", { status: 429 });
  const mgr = new ZeroCostApiManager({ env: fullEnv(), fetchImpl: fetchMock, retryBaseDelayMs: 1 });
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Hi" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("429"), { httpStatus: 429 });
    },
  });
  assert.equal(res.ok, false);
  assert.equal(res.providerId, null);
  assert.match(res.error?.message || "", /zero-cost|free/i);
});

test("8. Invalid API credentials (401) do NOT endlessly retry and switch immediately", async () => {
  let groqCalls = 0;
  const fetchMock: typeof fetch = async (input) => {
    const url = String(input);
    if (url.includes("api.groq.com")) {
      groqCalls += 1;
      return new Response("Invalid API key gsk_secret1234567890123456", { status: 401 });
    }
    if (url.includes("openrouter.ai")) {
      return makeSseResponse(["Saved by OpenRouter"]);
    }
    return new Response("Err", { status: 500 });
  };
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: fetchMock,
    maxTransientRetries: 2,
    retryBaseDelayMs: 1,
  });
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Auth test" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("429"), { httpStatus: 429 });
    },
  });
  assert.equal(groqCalls, 1, "401 must never retry endlessly");
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "openrouter");
  const groq = mgr.getStatusSnapshot().providers.find((p) => p.id === "groq")!;
  assert.equal(groq.status, "auth_error");
  assert.ok(!String(groq.stats.lastErrorMessage).includes("gsk_secret"));
});

test("9. Network timeout triggers bounded retry then failover", async () => {
  let groqCalls = 0;
  const fetchMock: typeof fetch = async (input) => {
    const url = String(input);
    if (url.includes("api.groq.com")) {
      groqCalls += 1;
      throw Object.assign(new Error("Request timed out"), { name: "AbortError" });
    }
    return makeSseResponse(["Backup OK"]);
  };
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: fetchMock,
    maxTransientRetries: 1,
    retryBaseDelayMs: 1,
  });
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Timeout test" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("429"), { httpStatus: 429 });
    },
  });
  assert.equal(groqCalls, 2);
  assert.equal(res.ok, true);
  assert.equal(res.providerId, "openrouter");
});

test("10. Conversation context, history & system instructions stay intact across failover", async () => {
  const captured: { payload: { messages?: Array<{ role: string; content: string }> } | null } = {
    payload: null,
  };
  const fetchMock: typeof fetch = async () => {
    throw new Error("Should not hit groq first");
  };
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: async (input, init) => {
      if (String(input).includes("api.groq.com")) {
        captured.payload = JSON.parse(String(init?.body || "{}"));
        return makeSseResponse(["Your name is Ankit."]);
      }
      return fetchMock(input, init);
    },
    retryBaseDelayMs: 1,
  });
  await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "SYSTEM: Always remember user context.",
    messages: [
      { role: "user", content: "My name is Ankit." },
      { role: "assistant", content: "Nice to meet you, Ankit!" },
      { role: "user", content: "What is my name?" },
    ],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("429"), { httpStatus: 429 });
    },
  });
  assert.ok(captured.payload?.messages);
  const msgs = captured.payload.messages;
  assert.equal(msgs[0].role, "system");
  assert.ok(msgs[0].content.includes("Always remember user context"));
  assert.equal(msgs[1].content, "My name is Ankit.");
  assert.equal(msgs[2].content, "Nice to meet you, Ankit!");
  assert.equal(msgs[3].content, "What is my name?");
});

test("11. Paid models are strictly rejected under FREE_ONLY mode", () => {
  const mgr = new ZeroCostApiManager({ env: fullEnv() });
  assert.equal(mgr.updateProvider("openrouter", { model: "openai/gpt-4o" }).ok, false);
  assert.equal(mgr.updateProvider("openrouter", { model: "anthropic/claude-3.5-sonnet" }).ok, false);
  assert.equal(mgr.updateProvider("openrouter", { model: "meta-llama/llama-3.3-70b-instruct" }).ok, false);
  assert.equal(mgr.updateProvider("gemini", { model: "gemini-3.1-flash-lite-image" }).ok, false);
  assert.equal(
    mgr.addCustomFreeProvider({
      name: "PaidTest",
      endpoint: "https://api.example.com/v1/chat/completions",
      model: "gpt-4o",
      freeConfirmed: true,
    }).ok,
    false
  );
  assert.equal(
    mgr.addCustomFreeProvider({
      name: "UnconfirmedTest",
      endpoint: "https://api.example.com/v1/chat/completions",
      model: "some-model",
      freeConfirmed: false,
    }).ok,
    false
  );
  // SSRF endpoint check
  assert.equal(isValidPublicHttpsEndpoint("http://127.0.0.1:8080/v1"), null);
  assert.equal(isValidPublicHttpsEndpoint("https://169.254.169.254/latest"), null);
});

test("12. Global zero-cost policy flags are strictly locked", () => {
  assert.equal(ZERO_COST_POLICY.FREE_ONLY, true);
  assert.equal(ZERO_COST_POLICY.PAID_API_ENABLED, false);
  assert.equal(ZERO_COST_POLICY.AUTO_BILLING, false);
  assert.equal(ZERO_COST_POLICY.AUTO_CREDIT_PURCHASE, false);
  assert.equal(Object.isFrozen(ZERO_COST_POLICY), true);
});

test("13. Primary provider automatically recovers after cooldown expires", async () => {
  let fakeNow = 1_000_000;
  const fetchMock: typeof fetch = async () => makeSseResponse(["Groq backup"]);
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: fetchMock,
    nowImpl: () => fakeNow,
    retryBaseDelayMs: 1,
  });

  // Trigger 60s rate-limit cooldown on Gemini
  const first = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "First" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("429 rate limit"), { httpStatus: 429 });
    },
  });
  assert.equal(first.providerId, "groq");
  assert.equal(mgr.getStatusSnapshot().providers.find((p) => p.id === "gemini")!.status, "cooling_down");

  // Advance clock past cooldown
  fakeNow += 120_000;
  const second = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Second" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async ({ onDelta }) => {
      onDelta("Gemini recovered!");
      return { emittedAny: true };
    },
  });
  assert.equal(second.providerId, "gemini");
  assert.equal(mgr.getStatusSnapshot().providers.find((p) => p.id === "gemini")!.status, "operational");
});

test("Bonus: secret redaction, masking, Retry-After parsing, and partial stream non-duplication", async () => {
  assert.ok(!redactSecrets("Failed key AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123").includes("AIzaSy"));
  assert.equal(maskSecret("gsk_1234567890abcdef"), "gsk_••••••cdef");
  assert.equal(parseRetryAfterMs("12"), 12_000);

  let groqCalled = false;
  const mgr = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: async () => {
      groqCalled = true;
      return makeSseResponse(["Duplicate!"]);
    },
    retryBaseDelayMs: 1,
  });
  const res = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Partial" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async () => {
      throw Object.assign(new Error("Stream dropped mid-way"), { partialStreamed: true });
    },
  });
  assert.equal(res.ok, false);
  assert.equal(groqCalled, false, "Must never duplicate output on next provider after partial stream");
});

test("14. Provider catalog includes all 8 required provider types", () => {
  const ids = PROVIDER_CATALOG.map((c) => c.id);
  for (const required of ["gemini", "groq", "openrouter", "cloudflare", "openai", "anthropic", "mistral", "custom"]) {
    assert.ok(ids.includes(required as (typeof ids)[number]), `Missing template: ${required}`);
  }
});

test("15. Manual CRUD: add, edit, reorder, enable/disable, delete & failover after manual config", async () => {
  const calls: string[] = [];
  const fetchMock: typeof fetch = async (input) => {
    calls.push(String(input));
    return makeSseResponse(["Hello from manual provider!"]);
  };
  const mgr = new ZeroCostApiManager({ env: {}, fetchImpl: fetchMock, retryBaseDelayMs: 1 });

  const added = mgr.addProvider({
    templateId: "custom",
    name: "Cerebras Free",
    endpoint: "https://api.cerebras.ai/v1/chat/completions",
    model: "llama3.1-8b",
    models: ["llama3.1-70b"],
    apiKey: "csk_fakeKeyValue1234567890",
    costClassification: "free_only",
    freeConfirmed: true,
  });
  assert.equal(added.ok, true);
  const cid = added.provider!.id;

  const edited = mgr.updateProvider(cid, {
    name: "Cerebras Renamed",
    endpoint: "https://api.cerebras.ai/v1/chat/completions",
    models: ["llama3.1-8b", "llama3.1-70b", "qwen-2.5-32b"],
  });
  assert.equal(edited.ok, true);
  assert.equal(edited.provider!.name, "Cerebras Renamed");
  assert.equal(edited.provider!.availableFreeModels.length, 3);

  assert.equal(mgr.reorderProviders([cid, "gemini", "groq", "openrouter", "cloudflare"]).ok, true);
  const snap = mgr.getStatusSnapshot();
  assert.equal(snap.providers[0].id, cid);
  assert.equal(snap.providers[0].priority, 1);

  const testRes = await mgr.testProvider(cid);
  assert.equal(testRes.ok, true);
  assert.match(testRes.message, /Connected/i);

  assert.equal(mgr.updateProvider(cid, { enabled: false }).provider!.status, "disabled");
  assert.equal(mgr.updateProvider(cid, { enabled: true }).provider!.status, "operational");

  let out = "";
  const exec = await mgr.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Hi" }],
    signal: new AbortController().signal,
    onDelta: (t) => (out += t),
  });
  assert.equal(exec.ok, true);
  assert.equal(exec.providerId, cid);
  assert.equal(out, "Hello from manual provider!");

  assert.equal(mgr.removeCustomProvider("gemini").ok, false);
  assert.equal(mgr.removeCustomProvider(cid).ok, true);
  assert.ok(!mgr.getStatusSnapshot().providers.some((p) => p.id === cid));
});

test("16. Multiple API keys rotate safely with per-key tracking, toggle, replace, and delete", async () => {
  const seenAuths: string[] = [];
  const fetchMock: typeof fetch = async (_input, init) => {
    const headers = init?.headers as Record<string, string>;
    seenAuths.push(headers?.Authorization || "");
    return makeSseResponse(["Rotated OK"]);
  };
  const mgr = new ZeroCostApiManager({ env: {}, fetchImpl: fetchMock, retryBaseDelayMs: 1 });

  const k1 = mgr.addProviderKey("groq", { label: "Groq Key 1", apiKey: "gsk_firstKey11111111111111" });
  const k2 = mgr.addProviderKey("groq", { label: "Groq Key 2", apiKey: "gsk_secondKey2222222222222" });
  assert.equal(k1.ok, true);
  assert.equal(k2.ok, true);
  assert.equal(k2.provider!.keyCount, 2);

  for (let i = 0; i < 2; i++) {
    const r = await mgr.executeStream({
      taskType: "chat",
      systemInstruction: "Sys",
      messages: [{ role: "user", content: `Msg ${i}` }],
      signal: new AbortController().signal,
      onDelta: () => undefined,
    });
    assert.equal(r.ok, true);
  }
  assert.ok(seenAuths.some((a) => a.includes("gsk_firstKey")));
  assert.ok(seenAuths.some((a) => a.includes("gsk_secondKey")));

  assert.equal(mgr.updateProviderKey("groq", k1.key!.id, { apiKey: "gsk_replacedKey33333333333" }).ok, true);
  assert.equal(mgr.updateProviderKey("groq", k2.key!.id, { enabled: false }).ok, true);
  assert.equal(mgr.deleteProviderKey("groq", k2.key!.id).ok, true);
  const groq = mgr.getStatusSnapshot().providers.find((p) => p.id === "groq")!;
  assert.equal(groq.keyCount, 1);
  assert.equal(groq.maskedKey, maskSecret("gsk_replacedKey33333333333"));
});

test("17. Encrypted AES-256-GCM vault persists secrets without plaintext on disk", () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "ankita-vault-test-"));
  const secretKey = "gsk_superSecretVaultKey9876543210";
  const adminPass = "StrongPass123";
  try {
    const mUnset = new ZeroCostApiManager({ env: {}, vaultDir: tmpDir });
    const blockedClaim = mUnset.claimAdminPassword(adminPass);
    assert.equal(blockedClaim.ok, false);
    assert.equal(blockedClaim.statusCode, 503);

    const m1 = new ZeroCostApiManager({ env: { ANKITA_ADMIN_PASSCODE: adminPass }, vaultDir: tmpDir });
    assert.equal(m1.claimAdminPassword("TakeoverAttempt").ok, false);
    assert.equal(m1.loginAdmin(adminPass).ok, true);
    m1.addProviderKey("groq", { label: "Vault Key", apiKey: secretKey });

    const vaultRaw = fs.readFileSync(path.join(tmpDir, "vault.json"), "utf8");
    assert.ok(!vaultRaw.includes(secretKey), "Vault must never persist plaintext API keys!");
    assert.ok(!vaultRaw.includes(adminPass), "Vault must never persist plaintext admin password!");

    const m2 = new ZeroCostApiManager({ env: { ANKITA_ADMIN_PASSCODE: adminPass }, vaultDir: tmpDir });
    const groq = m2.getStatusSnapshot().providers.find((p) => p.id === "groq")!;
    assert.equal(groq.configured, true);
    assert.equal(groq.maskedKey, maskSecret(secretKey));
    assert.equal(m2.loginAdmin(adminPass).ok, true);
    assert.equal(m2.loginAdmin("WrongPass").ok, false);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test("18. Paid providers (OpenAI, Anthropic, Mistral) blocked under FREE_ONLY until admin authorizes", () => {
  const mgr = new ZeroCostApiManager({ env: { ANKITA_ADMIN_PASSCODE: "AdminPass99" } });
  assert.equal(mgr.loginAdmin("AdminPass99").ok, true);

  assert.equal(
    mgr.addProvider({
      templateId: "openai",
      name: "OpenAI",
      model: "gpt-4o-mini",
      apiKey: "sk-proj-test1234567890",
      costClassification: "paid",
    }).ok,
    false
  );
  assert.equal(
    mgr.addProvider({
      templateId: "anthropic",
      name: "Anthropic Claude",
      model: "claude-3-5-haiku-latest",
      apiKey: "sk-ant-test1234567890",
      costClassification: "paid",
    }).ok,
    false
  );

  assert.equal(
    mgr.updatePolicy({ freeOnly: false, password: "wrong", confirmDisableFreeOnly: true }).ok,
    false
  );
  assert.equal(
    mgr.updatePolicy({ freeOnly: false, password: "AdminPass99", confirmDisableFreeOnly: false }).ok,
    false
  );

  const unlocked = mgr.updatePolicy({
    freeOnly: false,
    password: "AdminPass99",
    confirmDisableFreeOnly: true,
    reason: "Manual admin test",
  });
  assert.equal(unlocked.ok, true);
  assert.equal(unlocked.policy!.AUTO_BILLING, false);
  assert.equal(unlocked.policy!.AUTO_CREDIT_PURCHASE, false);

  const allowedOpenAi = mgr.addProvider({
    templateId: "openai",
    name: "OpenAI",
    model: "gpt-4o-mini",
    apiKey: "sk-proj-test1234567890",
    costClassification: "paid",
  });
  assert.equal(allowedOpenAi.ok, true);

  assert.equal(mgr.updatePolicy({ freeOnly: true, password: "" }).ok, true);
  assert.equal(
    mgr.getStatusSnapshot().providers.find((p) => p.id === allowedOpenAi.provider!.id)!.status,
    "paid_blocked"
  );
});

test("19. Per-model cooldown skips exhausted primary gemini-3.5-flash-lite immediately on subsequent requests", async () => {
  const modelsTried: string[] = [];
  const mgr = new ZeroCostApiManager({ env: fullEnv(), retryBaseDelayMs: 1 });

  const exec = async () =>
    mgr.executeStream({
      taskType: "chat",
      systemInstruction: "Sys",
      messages: [{ role: "user", content: "Hi" }],
      signal: new AbortController().signal,
      onDelta: () => undefined,
      geminiExecutor: async ({ model, onDelta }) => {
        modelsTried.push(model);
        if (model === "gemini-3.5-flash-lite") {
          throw Object.assign(
            new Error("429 Rate limit exceeded for model gemini-3.5-flash-lite (limit: 20 requests per day)"),
            { httpStatus: 429 }
          );
        }
        onDelta("OK from gemini-helium");
        return { emittedAny: true };
      },
    });

  const first = await exec();
  assert.equal(first.ok, true);
  assert.equal(first.model, "gemini-helium");
  assert.deepEqual(modelsTried, ["gemini-3.5-flash-lite", "gemini-helium"]);

  modelsTried.length = 0;
  const second = await exec();
  assert.equal(second.ok, true);
  assert.equal(second.model, "gemini-helium");
  assert.deepEqual(modelsTried, ["gemini-helium"]);
});

test("20. Primary gemini-3.5-flash-lite timeout falls back to gemini-helium, then to additional provider", async () => {
  // Case A: primary timeout -> automatic fallback to gemini-helium
  const triedA: string[] = [];
  const mgrA = new ZeroCostApiManager({ env: fullEnv(), retryBaseDelayMs: 1, maxTransientRetries: 0 });
  const resA = await mgrA.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Hello" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async ({ model, onDelta }) => {
      triedA.push(model);
      if (model === "gemini-3.5-flash-lite") {
        throw new Error("Gemini gemini-3.5-flash-lite timed out after 20s.");
      }
      onDelta("Fallback from helium");
      return { emittedAny: true };
    },
  });
  assert.equal(resA.ok, true);
  assert.equal(resA.providerId, "gemini");
  assert.equal(resA.model, "gemini-helium");
  assert.deepEqual(triedA, ["gemini-3.5-flash-lite", "gemini-helium"]);

  // Case B: both Gemini models fail -> falls back to next configured provider (groq)
  const triedB: string[] = [];
  let groqCalled = false;
  const fakeFetch: typeof fetch = async (input) => {
    const url = String(input);
    if (url.includes("api.groq.com")) {
      groqCalled = true;
      return new Response(
        'data: {"choices":[{"delta":{"content":"OK from Groq"}}]}\n\ndata: [DONE]\n\n',
        { status: 200, headers: { "Content-Type": "text/event-stream" } }
      );
    }
    return new Response("Not found", { status: 404 });
  };
  const mgrB = new ZeroCostApiManager({
    env: fullEnv(),
    fetchImpl: fakeFetch,
    retryBaseDelayMs: 1,
    maxTransientRetries: 0,
  });
  const resB = await mgrB.executeStream({
    taskType: "chat",
    systemInstruction: "Sys",
    messages: [{ role: "user", content: "Hello" }],
    signal: new AbortController().signal,
    onDelta: () => undefined,
    geminiExecutor: async ({ model }) => {
      triedB.push(model);
      throw new Error(`Gemini ${model} timed out.`);
    },
  });
  assert.equal(resB.ok, true);
  assert.equal(groqCalled, true);
  assert.equal(resB.providerId, "groq");
  assert.deepEqual(triedB, ["gemini-3.5-flash-lite", "gemini-helium"]);
});
