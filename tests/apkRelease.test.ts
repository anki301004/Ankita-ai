import test from "node:test";
import assert from "node:assert/strict";
import zlib from "zlib";
import {
  clearApkReleaseCache,
  EXPECTED_ANKITA_PACKAGE_ID,
  extractApkFromArtifactZip,
  extractPackageIdFromBinaryManifest,
  verifyApkBuffer,
} from "../src/lib/apkRelease.ts";
import {
  downloadCompanionApk,
  fetchCompanionApkStatus,
} from "../src/lib/companionDownload.ts";

function buildZip(entries: Array<{ name: string; data: Buffer; deflate?: boolean }>): Buffer {
  const localParts: Buffer[] = [];
  const centralParts: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, "utf8");
    const method = entry.deflate ? 8 : 0;
    const payload = entry.deflate ? zlib.deflateRawSync(entry.data) : entry.data;

    const lh = Buffer.alloc(30);
    lh.writeUInt32LE(0x04034b50, 0);
    lh.writeUInt16LE(20, 4);
    lh.writeUInt16LE(0x0800, 6);
    lh.writeUInt16LE(method, 8);
    lh.writeUInt32LE(0, 14);
    lh.writeUInt32LE(payload.length, 18);
    lh.writeUInt32LE(entry.data.length, 22);
    lh.writeUInt16LE(nameBuf.length, 26);
    localParts.push(lh, nameBuf, payload);

    const ch = Buffer.alloc(46);
    ch.writeUInt32LE(0x02014b50, 0);
    ch.writeUInt16LE(20, 4);
    ch.writeUInt16LE(20, 6);
    ch.writeUInt16LE(0x0800, 8);
    ch.writeUInt16LE(method, 10);
    ch.writeUInt32LE(0, 16);
    ch.writeUInt32LE(payload.length, 20);
    ch.writeUInt32LE(entry.data.length, 24);
    ch.writeUInt16LE(nameBuf.length, 28);
    ch.writeUInt32LE(offset, 42);
    centralParts.push(ch, nameBuf);

    offset += lh.length + nameBuf.length + payload.length;
  }

  const cd = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(cd.length, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...localParts, cd, eocd]);
}

function buildBinaryAxmlManifest(packageId: string, useUtf8: boolean): Buffer {
  const strings = ["manifest", "package", packageId];
  const encodedStrings: Buffer[] = [];
  const offsets: number[] = [];
  let cursor = 0;

  for (const s of strings) {
    offsets.push(cursor);
    if (useUtf8) {
      const strBytes = Buffer.from(s, "utf8");
      const entry = Buffer.concat([
        Buffer.from([s.length, strBytes.length]),
        strBytes,
        Buffer.from([0]),
      ]);
      encodedStrings.push(entry);
      cursor += entry.length;
    } else {
      const strBytes = Buffer.from(s, "utf16le");
      const lenBuf = Buffer.alloc(2);
      lenBuf.writeUInt16LE(s.length, 0);
      const entry = Buffer.concat([lenBuf, strBytes, Buffer.from([0, 0])]);
      encodedStrings.push(entry);
      cursor += entry.length;
    }
  }

  const poolHeaderSize = 28;
  const offsetsBuf = Buffer.alloc(strings.length * 4);
  offsets.forEach((off, idx) => offsetsBuf.writeUInt32LE(off, idx * 4));
  const stringsData = Buffer.concat(encodedStrings);
  const stringsStart = poolHeaderSize + offsetsBuf.length;
  const poolChunkSize = stringsStart + stringsData.length;

  const poolHeader = Buffer.alloc(poolHeaderSize);
  poolHeader.writeUInt16LE(0x0001, 0); // RES_STRING_POOL_TYPE
  poolHeader.writeUInt16LE(poolHeaderSize, 2);
  poolHeader.writeUInt32LE(poolChunkSize, 4);
  poolHeader.writeUInt32LE(strings.length, 8);
  poolHeader.writeUInt32LE(0, 12);
  poolHeader.writeUInt32LE(useUtf8 ? 0x0100 : 0, 16);
  poolHeader.writeUInt32LE(stringsStart, 20);
  poolHeader.writeUInt32LE(0, 24);

  // START_ELEMENT <manifest package="...">
  const elemSize = 36 + 20;
  const elem = Buffer.alloc(elemSize);
  elem.writeUInt16LE(0x0102, 0); // RES_XML_START_ELEMENT_TYPE
  elem.writeUInt16LE(16, 2);
  elem.writeUInt32LE(elemSize, 4);
  elem.writeInt32LE(1, 8); // line number
  elem.writeInt32LE(-1, 12); // comment
  elem.writeInt32LE(-1, 16); // ns
  elem.writeInt32LE(0, 20); // name = "manifest"
  elem.writeUInt16LE(20, 24); // attributeStart
  elem.writeUInt16LE(20, 26); // attributeSize
  elem.writeUInt16LE(1, 28); // attributeCount
  // attribute[0]: package = packageId
  elem.writeInt32LE(-1, 36); // ns
  elem.writeInt32LE(1, 40); // name = "package"
  elem.writeInt32LE(2, 44); // rawValue = packageId
  elem.writeUInt16LE(8, 48); // typedValue size
  elem.writeUInt8(0, 50); // res0
  elem.writeUInt8(0x03, 51); // TYPE_STRING
  elem.writeInt32LE(2, 52); // data = packageId

  const totalSize = 8 + poolChunkSize + elemSize;
  const rootHeader = Buffer.alloc(8);
  rootHeader.writeUInt16LE(0x0003, 0); // RES_XML_TYPE
  rootHeader.writeUInt16LE(8, 2);
  rootHeader.writeUInt32LE(totalSize, 4);

  return Buffer.concat([rootHeader, poolHeader, offsetsBuf, stringsData, elem]);
}

test("extractPackageIdFromBinaryManifest reads both UTF-16LE and UTF-8 AXML", () => {
  const utf16 = buildBinaryAxmlManifest("com.ankita.companion", false);
  const utf8 = buildBinaryAxmlManifest("com.ankita.companion", true);
  assert.equal(extractPackageIdFromBinaryManifest(utf16), EXPECTED_ANKITA_PACKAGE_ID);
  assert.equal(extractPackageIdFromBinaryManifest(utf8), EXPECTED_ANKITA_PACKAGE_ID);
  assert.equal(extractPackageIdFromBinaryManifest(Buffer.from("<html>not xml</html>")), null);
});

test("extractApkFromArtifactZip unwraps app-debug.apk and rejects source-code ZIPs", () => {
  const apk = buildZip([
    { name: "AndroidManifest.xml", data: buildBinaryAxmlManifest("com.ankita.companion", false) },
    { name: "classes.dex", data: Buffer.from("dex\n035\0fake") },
    { name: "resources.arsc", data: Buffer.from("arsc") },
  ]);
  const artifactZip = buildZip([{ name: "app-debug.apk", data: apk, deflate: true }]);

  const extracted = extractApkFromArtifactZip(artifactZip);
  assert.equal(extracted.ok, true);
  if (extracted.ok) {
    const check = verifyApkBuffer(extracted.apkBuffer);
    assert.equal(check.valid, true);
    assert.equal(check.packageId, EXPECTED_ANKITA_PACKAGE_ID);
  }

  const sourceZip = buildZip([
    { name: "ankita-gesture-companion/build.gradle.kts", data: Buffer.from("plugins {}") },
  ]);
  const rejected = extractApkFromArtifactZip(sourceZip);
  assert.equal(rejected.ok, false);
});

test("verifyApkBuffer rejects wrong package ID and missing classes.dex", () => {
  const wrongPkgApk = buildZip([
    { name: "AndroidManifest.xml", data: buildBinaryAxmlManifest("com.other.app", true) },
    { name: "classes.dex", data: Buffer.from("dex") },
    { name: "resources.arsc", data: Buffer.from("arsc") },
  ]);
  const wrongRes = verifyApkBuffer(wrongPkgApk);
  assert.equal(wrongRes.valid, false);
  assert.equal(wrongRes.packageId, "com.other.app");

  const incompleteApk = buildZip([
    { name: "AndroidManifest.xml", data: buildBinaryAxmlManifest("com.ankita.companion", true) },
  ]);
  const incRes = verifyApkBuffer(incompleteApk);
  assert.equal(incRes.valid, false);
  clearApkReleaseCache();
});

test("downloadCompanionApk accepts verified APK and rejects source ZIP or wrong package ID", async () => {
  const apk = buildZip([
    { name: "AndroidManifest.xml", data: buildBinaryAxmlManifest("com.ankita.companion", false) },
    { name: "classes.dex", data: Buffer.from("dex") },
    { name: "resources.arsc", data: Buffer.from("arsc") },
  ]);

  let savedName = "";
  let savedType = "";
  const okRes = await downloadCompanionApk({
    fetchImpl: async () =>
      new Response(apk.buffer.slice(apk.byteOffset, apk.byteOffset + apk.byteLength) as ArrayBuffer, {
        status: 200,
        headers: {
          "Content-Type": "application/vnd.android.package-archive",
          "X-Ankita-Package-Id": "com.ankita.companion",
        },
      }),
    triggerSave: (blob, filename) => {
      savedName = filename;
      savedType = blob.type;
    },
  });
  assert.equal(okRes.ok, true);
  assert.equal(savedName, "ankita-companion-debug.apk");
  assert.equal(savedType, "application/vnd.android.package-archive");

  let savedOnReject = false;
  const zipBlocked = await downloadCompanionApk({
    fetchImpl: async () =>
      new Response(apk.buffer.slice(apk.byteOffset, apk.byteOffset + apk.byteLength) as ArrayBuffer, {
        status: 200,
        headers: {
          "Content-Type": "application/zip",
          "X-Ankita-Package-Id": "com.ankita.companion",
        },
      }),
    triggerSave: () => {
      savedOnReject = true;
    },
  });
  assert.equal(zipBlocked.ok, false);
  if (!zipBlocked.ok) assert.equal(zipBlocked.reason, "not_apk");
  assert.equal(savedOnReject, false);

  const wrongPkgBlocked = await downloadCompanionApk({
    fetchImpl: async () =>
      new Response(apk.buffer.slice(apk.byteOffset, apk.byteOffset + apk.byteLength) as ArrayBuffer, {
        status: 200,
        headers: {
          "Content-Type": "application/vnd.android.package-archive",
          "X-Ankita-Package-Id": "com.wrong.app",
        },
      }),
    triggerSave: () => {
      savedOnReject = true;
    },
  });
  assert.equal(wrongPkgBlocked.ok, false);
  if (!wrongPkgBlocked.ok) assert.equal(wrongPkgBlocked.reason, "wrong_package");
  assert.equal(savedOnReject, false);

  const statusErr = await fetchCompanionApkStatus({
    fetchImpl: async () =>
      new Response("<!DOCTYPE html><html><title>Cookie check</title></html>", {
        status: 200,
        headers: { "Content-Type": "text/html" },
      }),
  });
  assert.equal(statusErr.available, false);
  assert.equal(statusErr.verified, false);
  assert.equal(statusErr.status, "html_response");
});
