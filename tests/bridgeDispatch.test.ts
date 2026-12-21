import test from "node:test";
import assert from "node:assert/strict";
import {
  checkCompanionBridgeStatus,
  computeNextLocalConnectionState,
  createBridgeCommandId,
  dispatchBridgeCommand,
  resetBridgeClientStateForTests,
} from "../src/lib/bridgeDispatch.ts";

test("computeNextLocalConnectionState transitions connected -> reconnecting -> disconnected -> connected", () => {
  const c1 = computeNextLocalConnectionState("disconnected", 0, true);
  assert.deepEqual(c1, { state: "connected", misses: 0, online: true });

  const miss1 = computeNextLocalConnectionState(c1.state, c1.misses, false);
  assert.deepEqual(miss1, { state: "reconnecting", misses: 1, online: true });

  const recovered = computeNextLocalConnectionState(miss1.state, miss1.misses, true);
  assert.deepEqual(recovered, { state: "connected", misses: 0, online: true });

  const missA = computeNextLocalConnectionState(recovered.state, recovered.misses, false);
  const missB = computeNextLocalConnectionState(missA.state, missA.misses, false);
  assert.deepEqual(missB, { state: "disconnected", misses: 2, online: false });
});

test("createBridgeCommandId emits unique command IDs for deduplication", () => {
  const id1 = createBridgeCommandId("click_text");
  const id2 = createBridgeCommandId("click_text");
  assert.notEqual(id1, id2);
  assert.match(id1, /^cmd-\d+-\d+-click_text$/);
});

test("dispatchBridgeCommand reports real element_not_found, security_blocked, and ok results", async () => {
  const origFetch = globalThis.fetch;
  try {
    resetBridgeClientStateForTests();
    let capturedId = "";
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url.endsWith("/ping")) {
        return new Response(JSON.stringify({ ok: true, connected: true }), { status: 200 });
      }
      if (url.endsWith("/execute")) {
        const parsed = JSON.parse(String(init?.body || "{}")) as Record<string, unknown>;
        if (typeof parsed.id === "string") capturedId = parsed.id;
        if (parsed.text === "songserrkkkjh") {
          return new Response(
            JSON.stringify({
              ok: false,
              errorCode: "ELEMENT_NOT_FOUND",
              message: 'Could not find clickable item matching "songserrkkkjh"',
              diagnostics: "pkg=com.google.android.youtube, attempts=2",
            }),
            { status: 200 }
          );
        }
        if (parsed.text === "Pay now") {
          return new Response(
            JSON.stringify({
              ok: false,
              errorCode: "SECURITY_BLOCKED",
              message: "Blocked for security: sensitive payment/OTP/password button.",
            }),
            { status: 200 }
          );
        }
        return new Response(
          JSON.stringify({ ok: true, errorCode: "NONE", message: "Typed text (length 5)" }),
          { status: 200 }
        );
      }
      return new Response("{}", { status: 404 });
    }) as typeof fetch;

    const status = await checkCompanionBridgeStatus("ANK482");
    assert.equal(status.connectionState, "connected");
    assert.equal(status.online, true);

    const missingRes = await dispatchBridgeCommand("ANK482", {
      action: "click_text",
      text: "songserrkkkjh",
    });
    assert.equal(missingRes.ok, false);
    assert.equal(missingRes.errorCode, "ELEMENT_NOT_FOUND");
    assert.ok(capturedId.length > 5);

    const blockedRes = await dispatchBridgeCommand("ANK482", {
      action: "click_text",
      text: "Pay now",
    });
    assert.equal(blockedRes.ok, false);
    assert.equal(blockedRes.errorCode, "SECURITY_BLOCKED");

    const okRes = await dispatchBridgeCommand("ANK482", {
      action: "type_text",
      text: "hello",
    });
    assert.equal(okRes.ok, true);
    assert.equal(okRes.errorCode, "NONE");
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("dispatchBridgeCommand reports timeout and disconnects after consecutive failures", async () => {
  const origFetch = globalThis.fetch;
  try {
    resetBridgeClientStateForTests();
    let mode: "ok" | "abort" | "fail" = "ok";
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input);
      if (mode === "ok" && url.endsWith("/ping")) {
        return new Response(JSON.stringify({ ok: true, connected: true }), { status: 200 });
      }
      if (mode === "abort") {
        const err = new Error("aborted");
        err.name = "AbortError";
        throw err;
      }
      if (mode === "fail") {
        throw new Error("ECONNREFUSED");
      }
      if (url.startsWith("/api/bridge/status")) {
        return new Response(JSON.stringify({ ok: true, online: false }), { status: 200 });
      }
      return new Response(JSON.stringify({ ok: true, online: false }), { status: 200 });
    }) as typeof fetch;

    const s0 = await checkCompanionBridgeStatus("ANK482");
    assert.equal(s0.connectionState, "connected");

    mode = "abort";
    const timedOut = await dispatchBridgeCommand("ANK482", { action: "tap", x: 0.5, y: 0.5 });
    assert.equal(timedOut.ok, false);
    assert.equal(timedOut.errorCode, "TIMEOUT");

    mode = "fail";
    const s2 = await checkCompanionBridgeStatus("ANK482");
    assert.equal(s2.connectionState, "disconnected");
    assert.equal(s2.online, false);

    // Reconnection restores connected cleanly without restart
    mode = "ok";
    const s3 = await checkCompanionBridgeStatus("ANK482");
    assert.equal(s3.connectionState, "connected");
    assert.equal(s3.online, true);
  } finally {
    globalThis.fetch = origFetch;
  }
});
