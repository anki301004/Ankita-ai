import test from "node:test";
import assert from "node:assert/strict";
import {
  fetchLiveVoiceOverlayState,
  sendLiveVoiceOverlayControl,
} from "../src/lib/bridgeDispatch.ts";

test("fetchLiveVoiceOverlayState returns parsed overlay session snapshot", async () => {
  const origFetch = globalThis.fetch;
  try {
    globalThis.fetch = (async () =>
      new Response(
        JSON.stringify({
          ok: true,
          state: "LISTENING",
          sessionActive: true,
          muted: false,
          paused: false,
          overlayVisible: true,
          overlayExpanded: false,
          overlayPermission: true,
          activeProvider: "Google Gemini",
          statusDetail: "Listening...",
          lastUserText: "hello",
          lastAssistantText: "Hi!",
          historyCount: 2,
          errorMessage: null,
        }),
        { status: 200 }
      )) as typeof fetch;

    const snap = await fetchLiveVoiceOverlayState();
    assert.ok(snap);
    assert.equal(snap?.state, "LISTENING");
    assert.equal(snap?.overlayVisible, true);
    assert.equal(snap?.activeProvider, "Google Gemini");
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("sendLiveVoiceOverlayControl forwards commands and reports disconnect honestly", async () => {
  const origFetch = globalThis.fetch;
  try {
    let sentBody: Record<string, unknown> | null = null;
    globalThis.fetch = (async (_input: RequestInfo | URL, init?: RequestInit) => {
      sentBody = JSON.parse(String(init?.body || "{}"));
      return new Response(
        JSON.stringify({ ok: true, errorCode: "NONE", message: "Toggled mute" }),
        { status: 200 }
      );
    }) as typeof fetch;

    const res = await sendLiveVoiceOverlayControl("mute");
    assert.equal(res.ok, true);
    assert.equal(res.errorCode, "NONE");
    assert.equal(sentBody?.["command"], "mute");

    globalThis.fetch = (async () => {
      throw new Error("ECONNREFUSED");
    }) as typeof fetch;
    const offline = await sendLiveVoiceOverlayControl("end");
    assert.equal(offline.ok, false);
    assert.equal(offline.errorCode, "BRIDGE_DISCONNECTED");
  } finally {
    globalThis.fetch = origFetch;
  }
});
