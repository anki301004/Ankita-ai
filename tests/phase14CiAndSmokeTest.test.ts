import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import { WebSocketServer } from "ws";
import {
  clampTimeoutMs,
  runSmokeTests,
  scanForSecretLeaks,
  validateBaseUrl,
} from "../scripts/smoke-test.ts";

const APK_WORKFLOW_PATH = ".github/workflows/build-student-ai-apk.yml";
const DOCKER_WORKFLOW_PATH = ".github/workflows/verify-docker.yml";
const DEPLOYMENT_DOC_PATH = "docs/DEPLOYMENT.md";

test("APK GitHub Actions workflow pins Bun 1.4.5 with frozen lockfile and preserves Android/Capacitor safeguards", () => {
  const wf = fs.readFileSync(APK_WORKFLOW_PATH, "utf8");

  assert.match(wf, /uses:\s*oven-sh\/setup-bun@v2/);
  assert.match(wf, /bun-version:\s*"1\.4\.5"/);
  assert.match(wf, /bun install --frozen-lockfile/);
  assert.match(wf, /bun run build/);
  // Root build must not use unlocked npm install
  assert.ok(!wf.includes("# Root repository currently has no package-lock.json"));

  // Preserved toolchain & Capacitor behavior
  assert.match(wf, /node-version:\s*"22"/);
  assert.match(wf, /java-version:\s*"21"/);
  assert.match(wf, /platforms;android-35 build-tools;35\.0\.0/);
  assert.match(wf, /workflow_dispatch:/);
  assert.match(wf, /production/);
  assert.match(wf, /local-dev/);
  assert.match(wf, /VITE_API_BASE_URL/);
  assert.match(wf, /actions\/upload-artifact@v4/);
  assert.match(wf, /com\.ankita\.studentaiassistant/);

  // Must not reference server-side secrets
  for (const forbidden of [
    "GEMINI_API_KEY",
    "ANKITA_SESSION_SECRET",
    "ANKITA_ADMIN_PASSCODE",
    "ANKITA_SECRETS_KEY",
    "FIREBASE_SERVICE_ACCOUNT_JSON",
    "REDIS_URL",
  ]) {
    assert.ok(!wf.includes(forbidden), `Workflow must not reference ${forbidden}`);
  }
});

test("Docker verification workflow uses BuildKit, frozen lockfile checks, and never pushes or deploys", () => {
  const wf = fs.readFileSync(DOCKER_WORKFLOW_PATH, "utf8");

  assert.match(wf, /pull_request:/);
  assert.match(wf, /workflow_dispatch:/);
  assert.match(wf, /contents:\s*read/);
  assert.match(wf, /DOCKER_BUILDKIT:\s*"1"/);
  assert.match(wf, /docker\/setup-buildx-action@v3/);
  assert.match(wf, /docker\/build-push-action@v6/);
  assert.match(wf, /push:\s*false/);
  assert.match(wf, /load:\s*true/);
  assert.match(wf, /bun install --frozen-lockfile/);
  assert.match(wf, /\/api\/health/);
  assert.ok(!/push:\s*true/.test(wf));
  assert.ok(!/gcloud\s+run\s+deploy/.test(wf));
  assert.ok(!/docker\/login-action/.test(wf));
});

test("Deployment documentation includes required warnings and prerequisites", () => {
  const doc = fs.readFileSync(DEPLOYMENT_DOC_PATH, "utf8");
  assert.match(doc, /APP_AUTH_MODE=optional/);
  assert.match(doc, /bun install --frozen-lockfile/);
  assert.match(doc, /verify-docker\.yml/);
  assert.match(doc, /scripts\/smoke-test\.ts/);
  assert.match(doc, /REDIS_URL/);
  assert.match(doc, /Firebase/);
  assert.match(doc, /Play Integrity/);
  assert.match(doc, /Cloud Run/);
});

test("Smoke-test helpers validate URLs, clamp timeouts, and detect secret patterns", () => {
  assert.equal(validateBaseUrl("https://ankita.run.app/").ok, true);
  assert.equal(validateBaseUrl("ftp://ankita.run.app").ok, false);
  assert.equal(validateBaseUrl("https://user:pass@ankita.run.app").ok, false);
  assert.equal(validateBaseUrl("https://ankita.run.app?token=abc").ok, false);
  assert.equal(validateBaseUrl("").ok, false);

  assert.equal(clampTimeoutMs(100), 1000);
  assert.equal(clampTimeoutMs(999_999), 60_000);
  assert.equal(clampTimeoutMs("invalid"), 10_000);

  const syntheticGoogleKey = `AIza${"0123456789ABCDEFabcdef".slice(0, 22)}`;
  assert.ok(scanForSecretLeaks(`{"k":"${syntheticGoogleKey}"}`).length >= 1);
  assert.equal(scanForSecretLeaks('{"ok":true,"providers":[]}').length, 0);
});

test("Smoke-test runner reports PASS/SKIP/FAIL accurately against ephemeral HTTP + WS server and never leaks secrets", async () => {
  const GOOD_TOKEN = "header.goodsig";
  const LEAK_MARKER = `AIza${"ZyXwVuTsRqPoNmLkJiHgFeDc"}`;
  let leakProviderSecret = false;
  let requireAuth = false;

  const server = http.createServer((req, res) => {
    res.setHeader("Content-Type", "application/json");
    if (req.url === "/api/health") {
      res.writeHead(200);
      res.end(JSON.stringify({ ok: true, configuredCount: 1, operationalCount: 1 }));
      return;
    }
    if (req.url === "/api/providers/status") {
      res.writeHead(200);
      res.end(
        JSON.stringify({
          providers: leakProviderSecret ? [{ id: "gemini", leaked: LEAK_MARKER }] : [{ id: "gemini" }],
        })
      );
      return;
    }
    if (req.url === "/api/voices") {
      const auth = req.headers.authorization || "";
      if (auth === `Bearer ${GOOD_TOKEN}`) {
        res.writeHead(200);
        res.end(JSON.stringify({ voices: [{ name: "hi-IN-female" }] }));
        return;
      }
      if (auth.startsWith("Bearer ")) {
        res.writeHead(401);
        res.end(JSON.stringify({ error: "Invalid token" }));
        return;
      }
      if (requireAuth) {
        res.writeHead(401);
        res.end(JSON.stringify({ error: "Auth required" }));
        return;
      }
      res.writeHead(200);
      res.end(JSON.stringify({ voices: [{ name: "hi-IN-female" }] }));
      return;
    }
    res.writeHead(404);
    res.end(JSON.stringify({ error: "Not found" }));
  });

  const wss = new WebSocketServer({
    server,
    path: "/api/live",
    handleProtocols: (protocols) => {
      for (const p of protocols) {
        if (p.startsWith("ankita-auth.")) return p;
      }
      return false;
    },
    verifyClient: ({ req }, cb) => {
      const rawProto = req.headers["sec-websocket-protocol"] || "";
      const proto = String(rawProto)
        .split(",")
        .map((s) => s.trim())
        .find((s) => s.startsWith("ankita-auth."));
      if (proto) {
        const token = proto.slice("ankita-auth.".length);
        if (token === GOOD_TOKEN) {
          cb(true);
          return;
        }
        cb(false, 401, "Invalid token");
        return;
      }
      if (requireAuth) {
        cb(false, 401, "Auth required");
        return;
      }
      cb(true);
    },
  });
  wss.on("connection", (ws) => {
    ws.on("error", () => {});
  });

  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  const baseUrl = `http://127.0.0.1:${port}`;

  try {
    // 1. Optional mode without credentials -> 6 PASS, 2 SKIP, 0 FAIL
    const noCreds = await runSmokeTests({ baseUrl, timeoutMs: 3000 });
    assert.equal(noCreds.failed, 0);
    assert.equal(noCreds.skipped, 2);
    assert.equal(noCreds.passed, 6);

    // 2. Required mode with valid session token -> 8 PASS, 0 SKIP, 0 FAIL
    requireAuth = true;
    const withCreds = await runSmokeTests({
      baseUrl,
      timeoutMs: 3000,
      expectAuthRequired: true,
      sessionToken: GOOD_TOKEN,
    });
    assert.equal(withCreds.failed, 0);
    assert.equal(withCreds.skipped, 0);
    assert.equal(withCreds.passed, 8);
    // Token value must never appear in report details
    assert.ok(!JSON.stringify(withCreds).includes(GOOD_TOKEN));

    // 3. Simulated secret leak in /api/providers/status -> FAIL without echoing secret value
    leakProviderSecret = true;
    const leaked = await runSmokeTests({
      baseUrl,
      timeoutMs: 3000,
      expectAuthRequired: true,
      sessionToken: GOOD_TOKEN,
    });
    assert.equal(leaked.failed, 1);
    const providerResult = leaked.results.find((r) => r.name.includes("/api/providers/status"));
    assert.equal(providerResult?.status, "fail");
    assert.ok(!JSON.stringify(leaked).includes(LEAK_MARKER));
  } finally {
    await new Promise<void>((resolve) => wss.close(() => resolve()));
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});
