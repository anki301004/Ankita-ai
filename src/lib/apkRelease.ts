import crypto from "crypto";
import fs from "fs";
import path from "path";
import zlib from "zlib";

export const EXPECTED_ANKITA_PACKAGE_ID = "com.ankita.companion";
export const APK_DOWNLOAD_FILENAME = "ankita-companion-debug.apk";
const DEFAULT_WORKFLOW_FILE = "build-apk.yml";
const DEFAULT_ARTIFACT_NAME = "ankita-gesture-companion-debug-apk";
const MAX_COMPRESSED_ARTIFACT_BYTES = 80 * 1024 * 1024; // 80 MB
const MAX_UNCOMPRESSED_APK_BYTES = 120 * 1024 * 1024; // 120 MB
const STATUS_CACHE_TTL_MS = 2 * 60 * 1000; // 2 minutes

const ALLOWED_REDIRECT_HOST_SUFFIXES = [
  "api.github.com",
  "github.com",
  ".githubusercontent.com",
  ".blob.core.windows.net",
];

export type ApkAvailabilityCode =
  | "ready"
  | "not_configured"
  | "missing_token"
  | "build_in_progress"
  | "build_failed"
  | "artifact_missing"
  | "invalid_apk"
  | "wrong_package"
  | "upstream_error";

export interface ApkVerificationResult {
  valid: boolean;
  packageId: string | null;
  hasManifest: boolean;
  hasDex: boolean;
  hasResources: boolean;
  sha256: string;
  sizeBytes: number;
  error: string | null;
}

export interface ApkStatusSnapshot {
  available: boolean;
  verified: boolean;
  status: ApkAvailabilityCode;
  packageId: string | null;
  expectedPackageId: string;
  fileName: string;
  sizeBytes: number;
  sha256: string | null;
  source: "github_actions" | "local_file" | "none";
  runId: number | null;
  runUrl: string | null;
  buildConclusion: string | null;
  updatedAt: string | null;
  error: string | null;
}

export interface ResolvedApkBundle {
  status: ApkStatusSnapshot;
  apkBuffer: Buffer | null;
}

interface ZipEntryRecord {
  name: string;
  method: number;
  compressedSize: number;
  uncompressedSize: number;
  localHeaderOffset: number;
}

/**
 * Pure-Node Central Directory parser for ZIP / APK buffers.
 */
function readZipCentralDirectory(buf: Buffer): ZipEntryRecord[] | null {
  if (buf.length < 22) return null;
  const searchStart = Math.max(0, buf.length - 65557);
  let eocdOffset = -1;
  for (let i = buf.length - 22; i >= searchStart; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocdOffset = i;
      break;
    }
  }
  if (eocdOffset < 0) return null;

  const entryCount = buf.readUInt16LE(eocdOffset + 10);
  const cdSize = buf.readUInt32LE(eocdOffset + 12);
  const cdOffset = buf.readUInt32LE(eocdOffset + 16);

  if (cdOffset + cdSize > buf.length || entryCount > 50000) return null;

  const entries: ZipEntryRecord[] = [];
  let pos = cdOffset;
  for (let i = 0; i < entryCount; i++) {
    if (pos + 46 > buf.length) return null;
    if (buf.readUInt32LE(pos) !== 0x02014b50) return null;

    const method = buf.readUInt16LE(pos + 10);
    const compressedSize = buf.readUInt32LE(pos + 20);
    const uncompressedSize = buf.readUInt32LE(pos + 24);
    const nameLen = buf.readUInt16LE(pos + 28);
    const extraLen = buf.readUInt16LE(pos + 30);
    const commentLen = buf.readUInt16LE(pos + 32);
    const localHeaderOffset = buf.readUInt32LE(pos + 42);

    if (pos + 46 + nameLen > buf.length) return null;
    const name = buf.subarray(pos + 46, pos + 46 + nameLen).toString("utf8");

    entries.push({
      name,
      method,
      compressedSize,
      uncompressedSize,
      localHeaderOffset,
    });
    pos += 46 + nameLen + extraLen + commentLen;
  }

  return entries;
}

function readZipEntryData(
  buf: Buffer,
  entry: ZipEntryRecord,
  maxBytes: number
): Buffer | null {
  if (entry.uncompressedSize > maxBytes || entry.compressedSize > maxBytes) {
    return null;
  }
  const lh = entry.localHeaderOffset;
  if (lh + 30 > buf.length || buf.readUInt32LE(lh) !== 0x04034b50) {
    return null;
  }
  const nameLen = buf.readUInt16LE(lh + 26);
  const extraLen = buf.readUInt16LE(lh + 28);
  const dataStart = lh + 30 + nameLen + extraLen;
  const dataEnd = dataStart + entry.compressedSize;
  if (dataStart < 0 || dataEnd > buf.length) return null;

  const compressed = buf.subarray(dataStart, dataEnd);
  if (entry.method === 0) {
    return Buffer.from(compressed);
  }
  if (entry.method === 8) {
    try {
      return zlib.inflateRawSync(compressed, { maxOutputLength: maxBytes });
    } catch {
      return null;
    }
  }
  return null;
}

/**
 * Extracts the compiled .apk entry from a GitHub Actions artifact ZIP wrapper.
 * Rejects source-code ZIPs and path-traversal entries.
 */
export function extractApkFromArtifactZip(
  zipBuffer: Buffer
): { ok: true; apkBuffer: Buffer; entryName: string } | { ok: false; error: string } {
  if (zipBuffer.length > MAX_COMPRESSED_ARTIFACT_BYTES) {
    return { ok: false, error: "Artifact ZIP exceeds maximum allowed size." };
  }
  const entries = readZipCentralDirectory(zipBuffer);
  if (!entries || entries.length === 0) {
    return { ok: false, error: "GitHub artifact is not a valid ZIP archive." };
  }

  // Prefer exact app-debug.apk, then any safe top-level/nested *.apk file.
  const apkEntries = entries.filter((e) => {
    const clean = e.name.replace(/\\/g, "/");
    if (clean.includes("..") || clean.startsWith("/") || clean.endsWith("/")) {
      return false;
    }
    return clean.toLowerCase().endsWith(".apk");
  });

  if (apkEntries.length === 0) {
    return {
      ok: false,
      error: "Artifact archive did not contain an installable .apk file.",
    };
  }

  const chosen =
    apkEntries.find((e) => /(^|\/)app-debug\.apk$/i.test(e.name)) ??
    apkEntries[0];

  const extracted = readZipEntryData(
    zipBuffer,
    chosen,
    MAX_UNCOMPRESSED_APK_BYTES
  );
  if (!extracted) {
    return {
      ok: false,
      error: "Failed to extract app-debug.apk from artifact archive.",
    };
  }

  return { ok: true, apkBuffer: extracted, entryName: chosen.name };
}

function decodeUtf16Length(buf: Buffer, offset: number): { len: number; next: number } {
  if (offset + 2 > buf.length) return { len: 0, next: buf.length };
  const first = buf.readUInt16LE(offset);
  if ((first & 0x8000) !== 0) {
    if (offset + 4 > buf.length) return { len: 0, next: buf.length };
    const second = buf.readUInt16LE(offset + 2);
    return { len: ((first & 0x7fff) << 16) | second, next: offset + 4 };
  }
  return { len: first, next: offset + 2 };
}

function decodeUtf8Length(buf: Buffer, offset: number): { len: number; next: number } {
  if (offset + 1 > buf.length) return { len: 0, next: buf.length };
  const first = buf.readUInt8(offset);
  if ((first & 0x80) !== 0) {
    if (offset + 2 > buf.length) return { len: 0, next: buf.length };
    const second = buf.readUInt8(offset + 1);
    return { len: ((first & 0x7f) << 8) | second, next: offset + 2 };
  }
  return { len: first, next: offset + 1 };
}

/**
 * Parses Android binary XML (AXML) to read the <manifest package="..."> attribute directly.
 */
export function extractPackageIdFromBinaryManifest(axml: Buffer): string | null {
  if (axml.length < 16) return null;
  if (axml.readUInt16LE(0) !== 0x0003) return null; // RES_XML_TYPE
  const rootHeaderSize = axml.readUInt16LE(2);
  let pos = rootHeaderSize;
  let strings: string[] = [];

  while (pos + 8 <= axml.length) {
    const chunkType = axml.readUInt16LE(pos);
    const chunkHeaderSize = axml.readUInt16LE(pos + 2);
    const chunkSize = axml.readUInt32LE(pos + 4);
    if (chunkSize < 8 || pos + chunkSize > axml.length) break;

    if (chunkType === 0x0001 && chunkSize >= 28) {
      // RES_STRING_POOL_TYPE
      const stringCount = axml.readUInt32LE(pos + 8);
      const flags = axml.readUInt32LE(pos + 16);
      const stringsStart = axml.readUInt32LE(pos + 20);
      const isUtf8 = (flags & 0x0100) !== 0;
      const offsetsStart = pos + chunkHeaderSize;
      const poolBase = pos + stringsStart;

      if (stringCount <= 50000 && offsetsStart + stringCount * 4 <= pos + chunkSize) {
        strings = new Array<string>(stringCount);
        for (let i = 0; i < stringCount; i++) {
          const relOffset = axml.readUInt32LE(offsetsStart + i * 4);
          const strPos = poolBase + relOffset;
          if (strPos >= pos + chunkSize) {
            strings[i] = "";
            continue;
          }
          if (isUtf8) {
            const u16 = decodeUtf8Length(axml, strPos);
            const u8 = decodeUtf8Length(axml, u16.next);
            const end = Math.min(u8.next + u8.len, pos + chunkSize);
            strings[i] = axml.subarray(u8.next, end).toString("utf8");
          } else {
            const u16 = decodeUtf16Length(axml, strPos);
            const end = Math.min(u16.next + u16.len * 2, pos + chunkSize);
            strings[i] = axml.subarray(u16.next, end).toString("utf16le");
          }
        }
      }
    } else if (chunkType === 0x0102 && chunkSize >= 36 && strings.length > 0) {
      // RES_XML_START_ELEMENT_TYPE
      const elemNameIdx = axml.readInt32LE(pos + 20);
      const elemName =
        elemNameIdx >= 0 && elemNameIdx < strings.length ? strings[elemNameIdx] : "";
      if (elemName === "manifest") {
        const attrStart = axml.readUInt16LE(pos + 24);
        const attrSize = axml.readUInt16LE(pos + 26);
        const attrCount = axml.readUInt16LE(pos + 28);
        const attrsBase = pos + 16 + attrStart;
        if (attrSize >= 20 && attrCount <= 100) {
          for (let a = 0; a < attrCount; a++) {
            const aPos = attrsBase + a * attrSize;
            if (aPos + 20 > pos + chunkSize) break;
            const attrNameIdx = axml.readInt32LE(aPos + 4);
            const attrName =
              attrNameIdx >= 0 && attrNameIdx < strings.length
                ? strings[attrNameIdx]
                : "";
            if (attrName === "package") {
              const rawValIdx = axml.readInt32LE(aPos + 8);
              const dataType = axml.readUInt8(aPos + 15);
              const dataVal = axml.readInt32LE(aPos + 16);
              if (rawValIdx >= 0 && rawValIdx < strings.length) {
                return strings[rawValIdx];
              }
              if (dataType === 0x03 && dataVal >= 0 && dataVal < strings.length) {
                return strings[dataVal];
              }
            }
          }
        }
      }
    }

    pos += chunkSize;
  }

  return null;
}

/**
 * Verifies an APK binary buffer:
 * - Valid ZIP container containing AndroidManifest.xml, classes*.dex, and resources.arsc
 * - Extracts package ID from binary AndroidManifest.xml
 * - Confirms exact expected package ID ("com.ankita.companion")
 */
export function verifyApkBuffer(
  apkBuffer: Buffer,
  expectedPackageId: string = EXPECTED_ANKITA_PACKAGE_ID
): ApkVerificationResult {
  const sha256 = crypto.createHash("sha256").update(apkBuffer).digest("hex");
  const sizeBytes = apkBuffer.length;

  const entries = readZipCentralDirectory(apkBuffer);
  if (!entries || entries.length === 0) {
    return {
      valid: false,
      packageId: null,
      hasManifest: false,
      hasDex: false,
      hasResources: false,
      sha256,
      sizeBytes,
      error: "File is not a valid APK/ZIP archive.",
    };
  }

  const manifestEntry = entries.find((e) => e.name === "AndroidManifest.xml");
  const hasDex = entries.some((e) => /^classes\d*\.dex$/i.test(e.name));
  const hasResources = entries.some((e) => e.name === "resources.arsc");

  if (!manifestEntry || !hasDex || !hasResources) {
    return {
      valid: false,
      packageId: null,
      hasManifest: Boolean(manifestEntry),
      hasDex,
      hasResources,
      sha256,
      sizeBytes,
      error:
        "Archive is missing compiled Android APK components (AndroidManifest.xml, classes.dex, or resources.arsc). Source code ZIPs are rejected.",
    };
  }

  const manifestData = readZipEntryData(apkBuffer, manifestEntry, 4 * 1024 * 1024);
  if (!manifestData) {
    return {
      valid: false,
      packageId: null,
      hasManifest: true,
      hasDex,
      hasResources,
      sha256,
      sizeBytes,
      error: "Could not read AndroidManifest.xml inside APK.",
    };
  }

  const packageId = extractPackageIdFromBinaryManifest(manifestData);
  if (!packageId) {
    return {
      valid: false,
      packageId: null,
      hasManifest: true,
      hasDex,
      hasResources,
      sha256,
      sizeBytes,
      error: "Could not verify package ID inside compiled AndroidManifest.xml.",
    };
  }

  if (packageId !== expectedPackageId) {
    return {
      valid: false,
      packageId,
      hasManifest: true,
      hasDex,
      hasResources,
      sha256,
      sizeBytes,
      error: `APK package ID mismatch: found "${packageId}", expected "${expectedPackageId}".`,
    };
  }

  return {
    valid: true,
    packageId,
    hasManifest: true,
    hasDex,
    hasResources,
    sha256,
    sizeBytes,
    error: null,
  };
}

function isAllowedGithubHost(rawUrl: string): boolean {
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol !== "https:") return false;
    const host = parsed.hostname.toLowerCase();
    return ALLOWED_REDIRECT_HOST_SUFFIXES.some((suffix) =>
      suffix.startsWith(".") ? host.endsWith(suffix) : host === suffix
    );
  } catch {
    return false;
  }
}

function sanitizeRepoSlug(raw: string): string | null {
  const clean = raw.trim().replace(/^https?:\/\/github\.com\//i, "").replace(/\.git$/i, "").replace(/\/+$/, "");
  return /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(clean) ? clean : null;
}

function sanitizeWorkflowFile(raw: string): string {
  const clean = raw.trim() || DEFAULT_WORKFLOW_FILE;
  return /^[A-Za-z0-9_.-]+\.ya?ml$/i.test(clean) ? clean : DEFAULT_WORKFLOW_FILE;
}

function resolveLocalApkPath(projectRoot: string): string | null {
  const configured = (process.env.ANKITA_APK_FILE_PATH || "").trim();
  const candidates = configured
    ? [path.resolve(projectRoot, configured)]
    : [path.resolve(projectRoot, "releases", "app-debug.apk")];

  const rootWithSep = path.resolve(projectRoot) + path.sep;
  for (const candidate of candidates) {
    if (!candidate.startsWith(rootWithSep)) continue;
    if (
      fs.existsSync(candidate) &&
      fs.statSync(candidate).isFile() &&
      candidate.toLowerCase().endsWith(".apk")
    ) {
      return candidate;
    }
  }
  return null;
}

function emptyStatus(
  status: ApkAvailabilityCode,
  error: string,
  extra: Partial<ApkStatusSnapshot> = {}
): ApkStatusSnapshot {
  return {
    available: false,
    verified: false,
    status,
    packageId: null,
    expectedPackageId: EXPECTED_ANKITA_PACKAGE_ID,
    fileName: APK_DOWNLOAD_FILENAME,
    sizeBytes: 0,
    sha256: null,
    source: "none",
    runId: null,
    runUrl: null,
    buildConclusion: null,
    updatedAt: null,
    error,
    ...extra,
  };
}

let cachedBundle: { expiresAt: number; bundle: ResolvedApkBundle } | null = null;

export function clearApkReleaseCache(): void {
  cachedBundle = null;
}

export interface ResolveApkOptions {
  projectRoot: string;
  forceRefresh?: boolean;
  fetchImpl?: typeof fetch;
}

/**
 * Resolves the latest verified installable APK (`com.ankita.companion`):
 * 1. Checks optional local prebuilt APK inside project root (e.g. releases/app-debug.apk).
 * 2. Fetches & extracts `app-debug.apk` from the latest GitHub Actions workflow artifact.
 * Never falls back to downloading Android source ZIP or raw artifact ZIP.
 */
export async function resolveVerifiedCompanionApk(
  options: ResolveApkOptions
): Promise<ResolvedApkBundle> {
  const now = Date.now();
  if (!options.forceRefresh && cachedBundle && cachedBundle.expiresAt > now) {
    return cachedBundle.bundle;
  }

  const cacheAndReturn = (bundle: ResolvedApkBundle, ttlMs = STATUS_CACHE_TTL_MS) => {
    cachedBundle = { expiresAt: Date.now() + ttlMs, bundle };
    return bundle;
  };

  // 1. Optional verified local APK file inside project root
  const localPath = resolveLocalApkPath(options.projectRoot);
  if (localPath) {
    try {
      const buf = fs.readFileSync(localPath);
      const check = verifyApkBuffer(buf);
      if (check.valid && check.packageId === EXPECTED_ANKITA_PACKAGE_ID) {
        return cacheAndReturn({
          apkBuffer: buf,
          status: {
            available: true,
            verified: true,
            status: "ready",
            packageId: check.packageId,
            expectedPackageId: EXPECTED_ANKITA_PACKAGE_ID,
            fileName: APK_DOWNLOAD_FILENAME,
            sizeBytes: check.sizeBytes,
            sha256: check.sha256,
            source: "local_file",
            runId: null,
            runUrl: null,
            buildConclusion: "success",
            updatedAt: fs.statSync(localPath).mtime.toISOString(),
            error: null,
          },
        });
      }
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            check.packageId ? "wrong_package" : "invalid_apk",
            check.error || "Local APK failed verification.",
            { source: "local_file", packageId: check.packageId }
          ),
        },
        30_000
      );
    } catch {
      // Fall through to GitHub Actions lookup
    }
  }

  // 2. GitHub Actions artifact lookup (server-side only; zero secrets in frontend)
  const repo = sanitizeRepoSlug(process.env.ANKITA_REPO || "");
  const token = (process.env.ANKITA_GITHUB_TOKEN || "").trim();
  const workflowFile = sanitizeWorkflowFile(process.env.GITHUB_WORKFLOW_FILE || "");
  const artifactName =
    (process.env.GITHUB_APK_ARTIFACT_NAME || "").trim() || DEFAULT_ARTIFACT_NAME;

  if (!repo) {
    return cacheAndReturn(
      {
        apkBuffer: null,
        status: emptyStatus(
          "not_configured",
          "GitHub repository is not configured for direct APK delivery yet. Set ANKITA_REPO and ANKITA_GITHUB_TOKEN in Settings → Secrets (or place a built app-debug.apk in releases/app-debug.apk)."
        ),
      },
      30_000
    );
  }

  if (!token) {
    return cacheAndReturn(
      {
        apkBuffer: null,
        status: emptyStatus(
          "missing_token",
          `GitHub Actions artifacts for ${repo} require a server-side ANKITA_GITHUB_TOKEN with actions:read permission to extract app-debug.apk automatically.`
        ),
      },
      30_000
    );
  }

  const fetchFn = options.fetchImpl ?? fetch;
  const ghHeaders = {
    Accept: "application/vnd.github+json",
    Authorization: `Bearer ${token}`,
    "User-Agent": "ankita-ai-companion-apk-fetcher",
    "X-GitHub-Api-Version": "2022-11-28",
  };

  try {
    const runsUrl = `https://api.github.com/repos/${repo}/actions/workflows/${encodeURIComponent(
      workflowFile
    )}/runs?per_page=5`;
    const runsRes = await fetchFn(runsUrl, { headers: ghHeaders });
    if (!runsRes.ok) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "upstream_error",
            `Could not check GitHub Actions build status for ${repo} (HTTP ${runsRes.status}).`
          ),
        },
        30_000
      );
    }

    const runsData = (await runsRes.json()) as {
      workflow_runs?: Array<{
        id: number;
        status: string;
        conclusion: string | null;
        html_url: string;
        updated_at: string;
      }>;
    };
    const runs = runsData.workflow_runs || [];
    if (runs.length === 0) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "artifact_missing",
            `No GitHub Actions runs found yet for ${workflowFile} in ${repo}. Trigger the workflow first.`
          ),
        },
        30_000
      );
    }

    const latestRun = runs[0];
    const latestSuccess = runs.find(
      (r) => r.status === "completed" && r.conclusion === "success"
    );

    if (!latestSuccess) {
      if (latestRun.status !== "completed") {
        return cacheAndReturn(
          {
            apkBuffer: null,
            status: emptyStatus(
              "build_in_progress",
              "GitHub Actions APK build is currently running. Check back once it finishes.",
              {
                source: "github_actions",
                runId: latestRun.id,
                runUrl: latestRun.html_url,
                updatedAt: latestRun.updated_at,
              }
            ),
          },
          15_000
        );
      }
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "build_failed",
            `Latest GitHub Actions APK build failed (${latestRun.conclusion || "error"}). Open the workflow run to inspect the build log.`,
            {
              source: "github_actions",
              runId: latestRun.id,
              runUrl: latestRun.html_url,
              buildConclusion: latestRun.conclusion,
              updatedAt: latestRun.updated_at,
            }
          ),
        },
        30_000
      );
    }

    // Reuse cached extracted APK if the winning runId hasn't changed
    if (
      cachedBundle?.bundle.apkBuffer &&
      cachedBundle.bundle.status.source === "github_actions" &&
      cachedBundle.bundle.status.runId === latestSuccess.id &&
      cachedBundle.bundle.status.verified
    ) {
      return cacheAndReturn(cachedBundle.bundle);
    }

    const artUrl = `https://api.github.com/repos/${repo}/actions/runs/${latestSuccess.id}/artifacts`;
    const artRes = await fetchFn(artUrl, { headers: ghHeaders });
    if (!artRes.ok) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "upstream_error",
            `Could not list artifacts for build #${latestSuccess.id} (HTTP ${artRes.status}).`,
            {
              source: "github_actions",
              runId: latestSuccess.id,
              runUrl: latestSuccess.html_url,
              buildConclusion: latestSuccess.conclusion,
            }
          ),
        },
        30_000
      );
    }

    const artData = (await artRes.json()) as {
      artifacts?: Array<{
        id: number;
        name: string;
        expired: boolean;
        archive_download_url: string;
      }>;
    };
    const artifact = (artData.artifacts || []).find(
      (a) => a.name === artifactName && !a.expired
    );
    if (!artifact) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "artifact_missing",
            `Artifact "${artifactName}" is missing or expired for run #${latestSuccess.id}. Re-run the GitHub Actions workflow.`,
            {
              source: "github_actions",
              runId: latestSuccess.id,
              runUrl: latestSuccess.html_url,
              buildConclusion: latestSuccess.conclusion,
            }
          ),
        },
        30_000
      );
    }

    if (!isAllowedGithubHost(artifact.archive_download_url)) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "upstream_error",
            "Blocked unexpected artifact download host from GitHub API."
          ),
        },
        30_000
      );
    }

    // Request artifact ZIP with manual redirect so we validate GitHub's signed blob host
    const zipRedirectRes = await fetchFn(artifact.archive_download_url, {
      headers: ghHeaders,
      redirect: "manual",
    });

    let zipRes = zipRedirectRes;
    if (zipRedirectRes.status >= 300 && zipRedirectRes.status < 400) {
      const location = zipRedirectRes.headers.get("location") || "";
      if (!isAllowedGithubHost(location)) {
        return cacheAndReturn(
          {
            apkBuffer: null,
            status: emptyStatus(
              "upstream_error",
              "Blocked unexpected redirect host while fetching APK artifact."
            ),
          },
          30_000
        );
      }
      // Do NOT forward GitHub Bearer token to the signed Azure blob storage URL
      zipRes = await fetchFn(location, {
        headers: { "User-Agent": "ankita-ai-companion-apk-fetcher" },
      });
    }

    if (!zipRes.ok) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            "upstream_error",
            `Failed to download GitHub Actions APK artifact (HTTP ${zipRes.status}).`,
            {
              source: "github_actions",
              runId: latestSuccess.id,
              runUrl: latestSuccess.html_url,
            }
          ),
        },
        30_000
      );
    }

    const zipBuffer = Buffer.from(await zipRes.arrayBuffer());
    const extracted = extractApkFromArtifactZip(zipBuffer);
    if (!extracted.ok) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus("invalid_apk", extracted.error, {
            source: "github_actions",
            runId: latestSuccess.id,
            runUrl: latestSuccess.html_url,
          }),
        },
        30_000
      );
    }

    const check = verifyApkBuffer(extracted.apkBuffer, EXPECTED_ANKITA_PACKAGE_ID);
    if (!check.valid || check.packageId !== EXPECTED_ANKITA_PACKAGE_ID) {
      return cacheAndReturn(
        {
          apkBuffer: null,
          status: emptyStatus(
            check.packageId ? "wrong_package" : "invalid_apk",
            check.error || "Extracted APK failed package ID verification.",
            {
              source: "github_actions",
              runId: latestSuccess.id,
              runUrl: latestSuccess.html_url,
              packageId: check.packageId,
            }
          ),
        },
        30_000
      );
    }

    return cacheAndReturn({
      apkBuffer: extracted.apkBuffer,
      status: {
        available: true,
        verified: true,
        status: "ready",
        packageId: check.packageId,
        expectedPackageId: EXPECTED_ANKITA_PACKAGE_ID,
        fileName: APK_DOWNLOAD_FILENAME,
        sizeBytes: check.sizeBytes,
        sha256: check.sha256,
        source: "github_actions",
        runId: latestSuccess.id,
        runUrl: latestSuccess.html_url,
        buildConclusion: latestSuccess.conclusion,
        updatedAt: latestSuccess.updated_at,
        error: null,
      },
    });
  } catch (err) {
    return cacheAndReturn(
      {
        apkBuffer: null,
        status: emptyStatus(
          "upstream_error",
          `Error checking APK release: ${
            err instanceof Error ? err.message : "network error"
          }`
        ),
      },
      30_000
    );
  }
}
