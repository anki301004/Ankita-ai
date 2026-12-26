import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { ZeroCostApiManager } from "../src/server/apiManager.ts";
import {
  CAPACITOR_ANDROID_ORIGIN,
  createOriginPolicyConfig,
  evaluateOrigin,
  isAllowedWebSocketOrigin,
  isTrustedProxyPeerIp,
  normalizeOrigin,
} from "../src/server/originSecurity.ts";

function makeReq(opts: {
  origin?: string;
  host?: string;
  forwardedHost?: string;
  forwardedProto?: string;
  remoteAddress?: string;
}) {
  const headers: Record<string, string> = {};
  if (opts.origin !== undefined) headers.origin = opts.origin;
  if (opts.host !== undefined) headers.host = opts.host;
  if (opts.forwardedHost !== undefined) headers["x-forwarded-host"] = opts.forwardedHost;
  if (opts.forwardedProto !== undefined) headers["x-forwarded-proto"] = opts.forwardedProto;
  return {
    headers,
    socket: { remoteAddress: opts.remoteAddress ?? "127.0.0.1" },
  };
}

test("normalizeOrigin validates and normalizes http/https origins only", () => {
  assert.equal(normalizeOrigin("https://Ankita.Example.com/api/chat?x=1"), "https://ankita.example.com");
  assert.equal(normalizeOrigin("http://localhost:3000/"), "http://localhost:3000");
  assert.equal(normalizeOrigin("javascript:alert(1)"), null);
  assert.equal(normalizeOrigin("ftp://example.com"), null);
  assert.equal(normalizeOrigin("not-a-url"), null);
  assert.equal(normalizeOrigin(""), null);
});

test("originSecurity grants cross-origin CORS exclusively to https://localhost", () => {
  const config = createOriginPolicyConfig({
    APP_URL: "https://ankita.onrender.com/app",
    RENDER: "true",
  });

  const cap = evaluateOrigin(
    makeReq({ origin: CAPACITOR_ANDROID_ORIGIN, host: "ankita.onrender.com" }),
    CAPACITOR_ANDROID_ORIGIN,
    config
  );
  assert.equal(cap.allowed, true);
  assert.equal(cap.isCrossOriginAllowlisted, true);
  assert.equal(cap.reason, "allowlisted_capacitor");

  const appUrl = evaluateOrigin(
    makeReq({ origin: "https://ankita.onrender.com", host: "127.0.0.1:3000" }),
    "https://ankita.onrender.com",
    config
  );
  assert.equal(appUrl.allowed, true);
  assert.equal(appUrl.isCrossOriginAllowlisted, false);
  assert.equal(appUrl.reason, "same_origin_app_url");

  const evil = evaluateOrigin(
    makeReq({ origin: "https://evil.example", host: "ankita.onrender.com" }),
    "https://evil.example",
    config
  );
  assert.equal(evil.allowed, false);
  assert.equal(evil.isCrossOriginAllowlisted, false);

  const httpLocal = evaluateOrigin(
    makeReq({ origin: "http://localhost", host: "ankita.onrender.com" }),
    "http://localhost",
    config
  );
  assert.equal(httpLocal.allowed, false);
  assert.equal(httpLocal.isCrossOriginAllowlisted, false);

  const aiStudioConfig = createOriginPolicyConfig({
    APP_URL: "https://ais-dev-abc123.asia-southeast1.run.app",
    K_SERVICE: "ankita-dev",
  });
  const pairedPre = evaluateOrigin(
    makeReq({ origin: "https://ais-pre-abc123.asia-southeast1.run.app", host: "127.0.0.1:3000" }),
    "https://ais-pre-abc123.asia-southeast1.run.app",
    aiStudioConfig
  );
  assert.equal(pairedPre.allowed, true);
  assert.equal(pairedPre.isCrossOriginAllowlisted, false);

  const wrongPre = evaluateOrigin(
    makeReq({ origin: "https://ais-pre-other999.asia-southeast1.run.app", host: "127.0.0.1:3000" }),
    "https://ais-pre-other999.asia-southeast1.run.app",
    aiStudioConfig
  );
  assert.equal(wrongPre.allowed, false);
});

test("originSecurity trusts X-Forwarded-Host only from trusted proxy peers or managed hosting", () => {
  const untrustedDirectConfig = createOriginPolicyConfig({});
  assert.equal(isTrustedProxyPeerIp("203.0.113.10"), false);
  assert.equal(isTrustedProxyPeerIp("127.0.0.1"), true);
  assert.equal(isTrustedProxyPeerIp("::ffff:127.0.0.1"), true);
  assert.equal(isTrustedProxyPeerIp("10.0.0.4"), true);
  assert.equal(isTrustedProxyPeerIp("192.168.1.25"), true);
  assert.equal(isTrustedProxyPeerIp("172.16.4.2"), true);

  // Spoofed forwarded header from public IP must be blocked
  const spoofed = evaluateOrigin(
    makeReq({
      origin: "https://evil.example",
      host: "ankita.onrender.com",
      forwardedHost: "evil.example",
      forwardedProto: "https",
      remoteAddress: "203.0.113.10",
    }),
    "https://evil.example",
    untrustedDirectConfig
  );
  assert.equal(spoofed.allowed, false);
  assert.equal(spoofed.reason, "untrusted_forwarded_host");

  // Managed proxy (Cloud Run / AI Studio / Render) with matching proto succeeds
  const managedConfig = createOriginPolicyConfig({ K_SERVICE: "ankita-preview" });
  const previewOk = evaluateOrigin(
    makeReq({
      origin: "https://ais-shared-preview.run.app",
      host: "127.0.0.1:3000",
      forwardedHost: "ais-shared-preview.run.app, edge.internal",
      forwardedProto: "https",
      remoteAddress: "203.0.113.10",
    }),
    "https://ais-shared-preview.run.app",
    managedConfig
  );
  assert.equal(previewOk.allowed, true);
  assert.equal(previewOk.isCrossOriginAllowlisted, false);
  assert.equal(previewOk.reason, "same_origin_forwarded_host");

  // Protocol mismatch must fail even behind trusted proxy
  const protoMismatch = evaluateOrigin(
    makeReq({
      origin: "http://ais-shared-preview.run.app",
      host: "127.0.0.1:3000",
      forwardedHost: "ais-shared-preview.run.app",
      forwardedProto: "https",
      remoteAddress: "127.0.0.1",
    }),
    "http://ais-shared-preview.run.app",
    managedConfig
  );
  assert.equal(protoMismatch.allowed, false);
  assert.equal(protoMismatch.reason, "protocol_mismatch");

  // Invalid X-Forwarded-Proto must also fail
  const invalidProto = evaluateOrigin(
    makeReq({
      origin: "https://ais-shared-preview.run.app",
      host: "127.0.0.1:3000",
      forwardedHost: "ais-shared-preview.run.app",
      forwardedProto: "wss",
      remoteAddress: "127.0.0.1",
    }),
    "https://ais-shared-preview.run.app",
    managedConfig
  );
  assert.equal(invalidProto.allowed, false);
  assert.equal(invalidProto.reason, "protocol_mismatch");
});

test("isAllowedWebSocketOrigin enforces exact same policy on /api/live upgrades", () => {
  const config = createOriginPolicyConfig({
    APP_URL: "https://ankita.onrender.com",
    RENDER: "true",
  });

  assert.equal(
    isAllowedWebSocketOrigin(makeReq({ origin: "https://evil.example", host: "ankita.onrender.com" }), config).allowed,
    false
  );
  assert.equal(
    isAllowedWebSocketOrigin(makeReq({ origin: "https://localhost", host: "ankita.onrender.com" }), config).allowed,
    true
  );
  assert.equal(
    isAllowedWebSocketOrigin(makeReq({ origin: "https://ankita.onrender.com", host: "127.0.0.1:3000" }), config).allowed,
    true
  );
  assert.equal(
    isAllowedWebSocketOrigin(makeReq({ host: "ankita.onrender.com" }), config).allowed,
    true
  );
});

test("apiManager vault-key helpers work without env vars, respect disable flags, and never leak keys", () => {
  const tmpVault = fs.mkdtempSync(path.join(os.tmpdir(), "ankita-final-test-"));
  try {
    const manager = new ZeroCostApiManager({ env: {}, vaultDir: tmpVault });

    assert.equal(manager.hasAnyConfiguredProvider(), false);
    assert.equal(manager.hasConfiguredGemini(), false);
    assert.equal(manager.getAvailableGeminiKey(), null);

    const fakeVaultGeminiKey = "AIzaSyTestVaultOnlyKey1234567890";
    const added = manager.addProviderKey("gemini", {
      label: "Vault Gemini",
      apiKey: fakeVaultGeminiKey,
    });
    assert.equal(added.ok, true);
    assert.ok(added.key?.id);

    assert.equal(manager.hasAnyConfiguredProvider(), true);
    assert.equal(manager.hasConfiguredGemini(), true);
    const resolved = manager.getAvailableGeminiKey();
    assert.ok(resolved);
    assert.equal(resolved.apiKey, fakeVaultGeminiKey);
    assert.equal(resolved.source, "vault");

    // Snapshot must NEVER expose raw vault key
    const snapJson = JSON.stringify(manager.getStatusSnapshot());
    assert.equal(snapJson.includes(fakeVaultGeminiKey), false);

    // Disabling the key removes availability
    manager.updateProviderKey("gemini", added.key.id, { enabled: false });
    assert.equal(manager.hasConfiguredGemini(), false);
    assert.equal(manager.getAvailableGeminiKey(), null);

    // Re-enabling key then disabling provider removes availability
    manager.updateProviderKey("gemini", added.key.id, { enabled: true });
    assert.equal(manager.hasConfiguredGemini(), true);
    manager.updateProvider("gemini", { enabled: false });
    assert.equal(manager.hasConfiguredGemini(), false);
    assert.equal(manager.getAvailableGeminiKey(), null);

    // Vault-only Groq key enables hasAnyConfiguredProvider() without Gemini
    const groqAdded = manager.addProviderKey("groq", {
      label: "Vault Groq",
      apiKey: "gsk_test_vault_only_1234567890",
    });
    assert.equal(groqAdded.ok, true);
    assert.equal(manager.hasAnyConfiguredProvider(), true);
    assert.equal(manager.hasConfiguredGemini(), false);
  } finally {
    fs.rmSync(tmpVault, { recursive: true, force: true });
  }
});

test("server.ts and AndroidManifest.xml satisfy integrated security and cleanup checks", () => {
  const serverSrc = fs.readFileSync(path.resolve("server.ts"), "utf8");
  const manifestSrc = fs.readFileSync(
    path.resolve("student-ai-android/android-overlay/AndroidManifest.xml"),
    "utf8"
  );

  // Android backup disabled
  assert.ok(manifestSrc.includes('android:allowBackup="false"'));
  assert.equal(manifestSrc.includes('android:allowBackup="true"'), false);

  // No obsolete Gesture Companion wording in live prompt or device_control tool
  assert.equal(serverSrc.includes("pairing Ankita Gesture Companion"), false);
  assert.equal(serverSrc.includes("via Ankita Gesture Companion"), false);

  // WebSocket origin verification wired
  assert.ok(serverSrc.includes("verifyClient:"));
  assert.ok(serverSrc.includes("isAllowedWebSocketOrigin"));

  // Upstream live turn cancellation wired
  assert.ok(serverSrc.includes("sendClientContent({ turnComplete: true })"));

  // No route-level process.env.GEMINI_API_KEY guards blocking vault keys
  const routeGuardHits = serverSrc.match(/if \([^\n]*process\.env\.GEMINI_API_KEY/g) ?? [];
  assert.deepEqual(routeGuardHits, []);
});
