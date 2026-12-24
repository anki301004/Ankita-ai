import test from "node:test";
import assert from "node:assert/strict";
import {
  normalizeApiBaseUrl,
  resolveApiUrl,
  resolveWebSocketUrl,
} from "../src/lib/api.ts";

test("normalizeApiBaseUrl handles empty, trailing slashes, subpaths, and invalid inputs", () => {
  assert.equal(normalizeApiBaseUrl(""), "");
  assert.equal(normalizeApiBaseUrl("   "), "");
  assert.equal(normalizeApiBaseUrl(undefined), "");
  assert.equal(normalizeApiBaseUrl("https://api.example.com"), "https://api.example.com");
  assert.equal(normalizeApiBaseUrl("https://api.example.com///"), "https://api.example.com");
  assert.equal(
    normalizeApiBaseUrl("https://example.com/ankita/api-root/"),
    "https://example.com/ankita/api-root"
  );
  assert.equal(normalizeApiBaseUrl("http://192.168.1.20:3000/"), "http://192.168.1.20:3000");
  assert.equal(normalizeApiBaseUrl("javascript:alert(1)"), "");
  assert.equal(normalizeApiBaseUrl("not-a-url"), "");
});

test("resolveApiUrl preserves relative URLs when unset and joins cleanly when configured", () => {
  assert.equal(resolveApiUrl("/api/chat", ""), "/api/chat");
  assert.equal(resolveApiUrl("/api/free/wiki?q=test&lang=en", ""), "/api/free/wiki?q=test&lang=en");
  assert.equal(
    resolveApiUrl("/api/chat", "https://ankita-backend.example.com/"),
    "https://ankita-backend.example.com/api/chat"
  );
  assert.equal(
    resolveApiUrl("api/health", "https://ankita-backend.example.com///"),
    "https://ankita-backend.example.com/api/health"
  );
  assert.equal(
    resolveApiUrl("/api/providers/status", "https://example.com/app/"),
    "https://example.com/app/api/providers/status"
  );
});

test("resolveApiUrl never rewrites local companion bridge or external URLs", () => {
  const backend = "https://ankita-backend.example.com";
  assert.equal(
    resolveApiUrl("http://127.0.0.1:8765/ping", backend),
    "http://127.0.0.1:8765/ping"
  );
  assert.equal(
    resolveApiUrl("http://127.0.0.1:8765/execute", backend),
    "http://127.0.0.1:8765/execute"
  );
  assert.equal(
    resolveApiUrl("https://external.service.example/hook", backend),
    "https://external.service.example/hook"
  );
  assert.equal(resolveApiUrl("data:image/png;base64,AAAA", backend), "data:image/png;base64,AAAA");
  assert.equal(resolveApiUrl("blob:https://localhost/123", backend), "blob:https://localhost/123");
});

test("resolveWebSocketUrl maps https->wss and http->ws and preserves subpath", () => {
  assert.equal(
    resolveWebSocketUrl("/api/live", "https://ankita-backend.example.com/"),
    "wss://ankita-backend.example.com/api/live"
  );
  assert.equal(
    resolveWebSocketUrl("/api/live", "http://192.168.1.50:3000/"),
    "ws://192.168.1.50:3000/api/live"
  );
  assert.equal(
    resolveWebSocketUrl("/api/live", "https://example.com/ankita/"),
    "wss://example.com/ankita/api/live"
  );
});
