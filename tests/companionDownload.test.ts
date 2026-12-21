import test from "node:test";
import assert from "node:assert/strict";
import {
  downloadCompanionZip,
  isHtmlPayload,
  isValidZipBytes,
} from "../src/lib/companionDownload.ts";

function buildMinimalZipBytes(): Uint8Array {
  // Minimal valid empty ZIP EOCD (22 bytes: PK\x05\x06...)
  const empty = new Uint8Array(22);
  empty[0] = 0x50;
  empty[1] = 0x4b;
  empty[2] = 0x05;
  empty[3] = 0x06;
  return empty;
}

function buildZipWithLocalHeaderBytes(): Uint8Array {
  // Local header (PK\x03\x04) + minimal padding + EOCD (PK\x05\x06)
  const buf = new Uint8Array(52);
  buf[0] = 0x50;
  buf[1] = 0x4b;
  buf[2] = 0x03;
  buf[3] = 0x04;
  buf[30] = 0x50;
  buf[31] = 0x4b;
  buf[32] = 0x05;
  buf[33] = 0x06;
  return buf;
}

test("isValidZipBytes accepts valid ZIP headers and rejects corrupt or HTML data", () => {
  assert.equal(isValidZipBytes(buildMinimalZipBytes()), true);
  assert.equal(isValidZipBytes(buildZipWithLocalHeaderBytes()), true);
  assert.equal(isValidZipBytes(new Uint8Array([0x3c, 0x21, 0x64, 0x6f])), false);
  assert.equal(isValidZipBytes(new Uint8Array(10)), false);
  assert.equal(isValidZipBytes(new Uint8Array(40)), false);
});

test("isHtmlPayload detects text/html headers and cookie-check HTML bodies", () => {
  const htmlBytes = new TextEncoder().encode(
    "<!DOCTYPE html><html><head><title>Cookie check</title></head></html>"
  );
  assert.equal(isHtmlPayload(htmlBytes, "text/html"), true);
  assert.equal(isHtmlPayload(htmlBytes, "application/zip"), true);
  assert.equal(isHtmlPayload(buildZipWithLocalHeaderBytes(), "application/zip"), false);
});

test("downloadCompanionZip saves valid ZIP and sets application/zip MIME type", async () => {
  const zipBytes = buildZipWithLocalHeaderBytes();
  let savedName = "";
  let savedType = "";
  let savedSize = 0;

  const res = await downloadCompanionZip({
    fetchImpl: async () =>
      new Response(zipBytes.slice().buffer, {
        status: 200,
        headers: { "Content-Type": "application/zip" },
      }),
    triggerSave: (blob, filename) => {
      savedName = filename;
      savedType = blob.type;
      savedSize = blob.size;
    },
  });

  assert.equal(res.ok, true);
  assert.equal(savedName, "ankita-gesture-companion.zip");
  assert.equal(savedType, "application/zip");
  assert.equal(savedSize, zipBytes.length);
});

test("downloadCompanionZip rejects 302 cookie-check redirect without saving", async () => {
  let saved = false;
  const res = await downloadCompanionZip({
    fetchImpl: async () =>
      ({
        type: "opaqueredirect",
        status: 0,
        ok: false,
        redirected: false,
        url: "/api/companion/download",
        headers: new Headers(),
      }) as Response,
    triggerSave: () => {
      saved = true;
    },
  });

  assert.equal(res.ok, false);
  if (!res.ok) assert.equal(res.reason, "cookie_check");
  assert.equal(saved, false);
});

test("downloadCompanionZip rejects 200 text/html Cookie check response without saving", async () => {
  let saved = false;
  const html = "<!DOCTYPE html><html><title>Cookie check</title></html>";
  const res = await downloadCompanionZip({
    fetchImpl: async () =>
      new Response(html, {
        status: 200,
        headers: { "Content-Type": "text/html; charset=utf-8" },
      }),
    triggerSave: () => {
      saved = true;
    },
  });

  assert.equal(res.ok, false);
  if (!res.ok) assert.equal(res.reason, "html_response");
  assert.equal(saved, false);
});

test("downloadCompanionZip rejects HTML spoofed with application/zip header", async () => {
  let saved = false;
  const html = "<!DOCTYPE html><html><script>location='__cookie_check.html'</script></html>";
  const res = await downloadCompanionZip({
    fetchImpl: async () =>
      new Response(html, {
        status: 200,
        headers: { "Content-Type": "application/zip" },
      }),
    triggerSave: () => {
      saved = true;
    },
  });

  assert.equal(res.ok, false);
  if (!res.ok) assert.equal(res.reason, "html_response");
  assert.equal(saved, false);
});

test("downloadCompanionZip rejects invalid binary bytes and HTTP errors", async () => {
  let saved = false;
  const badZip = await downloadCompanionZip({
    fetchImpl: async () =>
      new Response(new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]), {
        status: 200,
        headers: { "Content-Type": "application/zip" },
      }),
    triggerSave: () => {
      saved = true;
    },
  });
  assert.equal(badZip.ok, false);
  if (!badZip.ok) assert.equal(badZip.reason, "invalid_zip");
  assert.equal(saved, false);

  const serverErr = await downloadCompanionZip({
    fetchImpl: async () =>
      new Response(JSON.stringify({ error: "fail" }), {
        status: 500,
        headers: { "Content-Type": "application/json" },
      }),
    triggerSave: () => {
      saved = true;
    },
  });
  assert.equal(serverErr.ok, false);
  if (!serverErr.ok) assert.equal(serverErr.reason, "http_error");
  assert.equal(saved, false);
});
