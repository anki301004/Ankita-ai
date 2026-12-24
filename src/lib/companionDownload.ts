import { resolveApiUrl } from "./api.ts";

export const COMPANION_ZIP_URL = "/api/companion/download";
export const COMPANION_ZIP_FILENAME = "ankita-gesture-companion.zip";

export type CompanionDownloadResult =
  | { ok: true; filename: string; sizeBytes: number }
  | {
      ok: false;
      reason:
        | "cookie_check"
        | "html_response"
        | "invalid_zip"
        | "http_error"
        | "network_error";
      error: string;
    };

export interface DownloadCompanionOptions {
  url?: string;
  filename?: string;
  fetchImpl?: typeof fetch;
  triggerSave?: (blob: Blob, filename: string) => void;
}

/**
 * Checks whether raw bytes begin with HTML or contain AI Studio's Cookie Check page.
 */
export function isHtmlPayload(
  bytes: Uint8Array,
  contentType?: string | null
): boolean {
  const ct = (contentType || "").toLowerCase();
  if (ct.includes("text/html") || ct.includes("application/xhtml+xml")) {
    return true;
  }
  const sampleLen = Math.min(bytes.length, 512);
  if (sampleLen === 0) return false;
  let ascii = "";
  for (let i = 0; i < sampleLen; i++) {
    ascii += String.fromCharCode(bytes[i]);
  }
  const trimmed = ascii.trimStart().toLowerCase();
  return (
    trimmed.startsWith("<!doctype html") ||
    trimmed.startsWith("<html") ||
    trimmed.startsWith("<?xml") ||
    trimmed.includes("__cookie_check") ||
    trimmed.includes("<title>cookie check")
  );
}

/**
 * Validates that raw bytes represent a real ZIP archive:
 * - Minimum 22 bytes (End of Central Directory size)
 * - Starts with local file header PK\x03\x04 (or empty archive EOCD PK\x05\x06)
 * - Contains End of Central Directory signature PK\x05\x06 within trailing 65,557 bytes
 */
export function isValidZipBytes(bytes: Uint8Array): boolean {
  if (bytes.length < 22) return false;

  const isLocalHeader =
    bytes[0] === 0x50 &&
    bytes[1] === 0x4b &&
    bytes[2] === 0x03 &&
    bytes[3] === 0x04;
  const isEmptyEocd =
    bytes[0] === 0x50 &&
    bytes[1] === 0x4b &&
    bytes[2] === 0x05 &&
    bytes[3] === 0x06;

  if (!isLocalHeader && !isEmptyEocd) return false;

  const searchStart = Math.max(0, bytes.length - 65557);
  for (let i = bytes.length - 22; i >= searchStart; i--) {
    if (
      bytes[i] === 0x50 &&
      bytes[i + 1] === 0x4b &&
      bytes[i + 2] === 0x05 &&
      bytes[i + 3] === 0x06
    ) {
      return true;
    }
  }
  return false;
}

function defaultTriggerSave(blob: Blob, filename: string): void {
  const objectUrl = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = objectUrl;
  link.download = filename;
  link.rel = "noopener";
  link.style.display = "none";
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  // Delay revocation slightly so Android Chrome / tablet browsers finish reading the blob.
  window.setTimeout(() => {
    URL.revokeObjectURL(objectUrl);
  }, 1500);
}

/**
 * Fetches the Android companion ZIP inside the authenticated page context
 * (preventing Android DownloadManager / bare <a download> links from dropping
 * AI Studio's partitioned auth cookie and saving __cookie_check.html instead).
 * Rejects redirects, HTML responses, and invalid binary archives before saving.
 */
export async function downloadCompanionZip(
  options: DownloadCompanionOptions = {}
): Promise<CompanionDownloadResult> {
  const url = resolveApiUrl(options.url ?? COMPANION_ZIP_URL);
  const filename = options.filename ?? COMPANION_ZIP_FILENAME;
  const fetchFn = options.fetchImpl ?? fetch;
  const saveFn = options.triggerSave ?? defaultTriggerSave;

  let res: Response;
  try {
    res = await fetchFn(url, {
      method: "GET",
      credentials: "include",
      cache: "no-store",
      redirect: "manual",
      headers: {
        Accept: "application/zip, application/octet-stream;q=0.9",
      },
    });
  } catch (err) {
    return {
      ok: false,
      reason: "network_error",
      error: `Download failed due to a network error: ${
        err instanceof Error ? err.message : "check connection and retry"
      }`,
    };
  }

  // Browser received a 3xx redirect (e.g. AI Studio /__cookie_check.html).
  if (
    res.type === "opaqueredirect" ||
    (res.status >= 300 && res.status < 400) ||
    (res.redirected && res.url.includes("__cookie_check"))
  ) {
    return {
      ok: false,
      reason: "cookie_check",
      error:
        "Browser blocked the ZIP download with a cookie-check redirect. Refresh this page (or open ANKITA in a full browser tab) and tap App (.zip) again.",
    };
  }

  if (!res.ok) {
    return {
      ok: false,
      reason: "http_error",
      error: `Companion ZIP download failed (HTTP ${res.status}).`,
    };
  }

  const contentType = res.headers.get("content-type");
  if (
    contentType &&
    (contentType.toLowerCase().includes("text/html") ||
      contentType.toLowerCase().includes("application/xhtml+xml"))
  ) {
    return {
      ok: false,
      reason: "html_response",
      error:
        "Server returned an HTML login/cookie-check page instead of a ZIP file. Save cancelled so no broken .html file is downloaded.",
    };
  }

  const buffer = await res.arrayBuffer();
  const bytes = new Uint8Array(buffer);

  if (isHtmlPayload(bytes, contentType)) {
    return {
      ok: false,
      reason: "html_response",
      error:
        "Downloaded payload was HTML instead of a ZIP archive (likely a cookie check page). Save cancelled.",
    };
  }

  if (!isValidZipBytes(bytes)) {
    return {
      ok: false,
      reason: "invalid_zip",
      error:
        "Downloaded file did not pass ZIP archive validation (missing PK signature). Save cancelled.",
    };
  }

  const blob = new Blob([bytes], { type: "application/zip" });
  saveFn(blob, filename);
  return {
    ok: true,
    filename,
    sizeBytes: bytes.length,
  };
}

export const COMPANION_APK_STATUS_URL = "/api/companion/apk/status";
export const COMPANION_APK_DOWNLOAD_URL = "/api/companion/apk/download";
export const COMPANION_APK_FILENAME = "ankita-companion-debug.apk";
export const EXPECTED_COMPANION_PACKAGE_ID = "com.ankita.companion";

export interface CompanionApkStatus {
  available: boolean;
  verified: boolean;
  status: string;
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

export type CompanionApkDownloadResult =
  | { ok: true; filename: string; sizeBytes: number; packageId: string }
  | {
      ok: false;
      reason:
        | "cookie_check"
        | "html_response"
        | "not_apk"
        | "wrong_package"
        | "unavailable"
        | "http_error"
        | "network_error";
      error: string;
    };

export async function fetchCompanionApkStatus(
  options: { url?: string; forceRefresh?: boolean; fetchImpl?: typeof fetch } = {}
): Promise<CompanionApkStatus> {
  const base = resolveApiUrl(options.url ?? COMPANION_APK_STATUS_URL);
  const target = options.forceRefresh ? `${base}?refresh=1` : base;
  const fetchFn = options.fetchImpl ?? fetch;

  try {
    const res = await fetchFn(target, {
      method: "GET",
      credentials: "include",
      cache: "no-store",
      redirect: "manual",
      headers: { Accept: "application/json" },
    });

    if (
      res.type === "opaqueredirect" ||
      (res.status >= 300 && res.status < 400)
    ) {
      return {
        available: false,
        verified: false,
        status: "cookie_check",
        packageId: null,
        expectedPackageId: EXPECTED_COMPANION_PACKAGE_ID,
        fileName: COMPANION_APK_FILENAME,
        sizeBytes: 0,
        sha256: null,
        source: "none",
        runId: null,
        runUrl: null,
        buildConclusion: null,
        updatedAt: null,
        error:
          "Browser blocked the APK status check with a cookie-check redirect. Refresh or open ANKITA in a full browser tab.",
      };
    }

    const ct = (res.headers.get("content-type") || "").toLowerCase();
    if (!ct.includes("application/json")) {
      return {
        available: false,
        verified: false,
        status: "html_response",
        packageId: null,
        expectedPackageId: EXPECTED_COMPANION_PACKAGE_ID,
        fileName: COMPANION_APK_FILENAME,
        sizeBytes: 0,
        sha256: null,
        source: "none",
        runId: null,
        runUrl: null,
        buildConclusion: null,
        updatedAt: null,
        error:
          "APK status check returned an unexpected page instead of status data.",
      };
    }

    const data = (await res.json()) as CompanionApkStatus;
    return data;
  } catch (err) {
    return {
      available: false,
      verified: false,
      status: "network_error",
      packageId: null,
      expectedPackageId: EXPECTED_COMPANION_PACKAGE_ID,
      fileName: COMPANION_APK_FILENAME,
      sizeBytes: 0,
      sha256: null,
      source: "none",
      runId: null,
      runUrl: null,
      buildConclusion: null,
      updatedAt: null,
      error: `Could not verify APK availability: ${
        err instanceof Error ? err.message : "network error"
      }`,
    };
  }
}

export async function downloadCompanionApk(
  options: DownloadCompanionOptions & { expectedPackageId?: string } = {}
): Promise<CompanionApkDownloadResult> {
  const url = resolveApiUrl(options.url ?? COMPANION_APK_DOWNLOAD_URL);
  const filename = options.filename ?? COMPANION_APK_FILENAME;
  const expectedPkg = options.expectedPackageId ?? EXPECTED_COMPANION_PACKAGE_ID;
  const fetchFn = options.fetchImpl ?? fetch;
  const saveFn = options.triggerSave ?? defaultTriggerSave;

  let res: Response;
  try {
    res = await fetchFn(url, {
      method: "GET",
      credentials: "include",
      cache: "no-store",
      redirect: "manual",
      headers: {
        Accept: "application/vnd.android.package-archive",
      },
    });
  } catch (err) {
    return {
      ok: false,
      reason: "network_error",
      error: `APK download failed due to a network error: ${
        err instanceof Error ? err.message : "check connection and retry"
      }`,
    };
  }

  if (
    res.type === "opaqueredirect" ||
    (res.status >= 300 && res.status < 400) ||
    (res.redirected && res.url.includes("__cookie_check"))
  ) {
    return {
      ok: false,
      reason: "cookie_check",
      error:
        "Browser blocked the APK download with a cookie-check redirect. Refresh or open ANKITA in a full browser tab and try again.",
    };
  }

  const contentType = (res.headers.get("content-type") || "").toLowerCase();
  if (!res.ok) {
    if (contentType.includes("application/json")) {
      try {
        const body = (await res.json()) as { error?: string };
        return {
          ok: false,
          reason: "unavailable",
          error: body.error || `APK is not available yet (HTTP ${res.status}).`,
        };
      } catch {
        // Fall through
      }
    }
    return {
      ok: false,
      reason: "http_error",
      error: `APK download failed (HTTP ${res.status}).`,
    };
  }

  if (
    contentType.includes("text/html") ||
    contentType.includes("application/xhtml+xml")
  ) {
    return {
      ok: false,
      reason: "html_response",
      error:
        "Server returned an HTML page instead of an APK file. Download cancelled.",
    };
  }

  if (!contentType.includes("application/vnd.android.package-archive")) {
    return {
      ok: false,
      reason: "not_apk",
      error:
        "Server did not return an Android APK archive (source ZIPs and artifact ZIPs are blocked). Download cancelled.",
    };
  }

  const pkgHeader = res.headers.get("x-ankita-package-id");
  if (!pkgHeader || pkgHeader.trim() !== expectedPkg) {
    return {
      ok: false,
      reason: "wrong_package",
      error: `APK package verification failed (expected ${expectedPkg}, received ${
        pkgHeader || "unknown"
      }). Download cancelled.`,
    };
  }

  const bytes = new Uint8Array(await res.arrayBuffer());
  if (isHtmlPayload(bytes, contentType)) {
    return {
      ok: false,
      reason: "html_response",
      error: "Downloaded payload was HTML instead of an APK. Download cancelled.",
    };
  }

  if (!isValidZipBytes(bytes)) {
    return {
      ok: false,
      reason: "not_apk",
      error: "Downloaded APK failed binary integrity verification. Download cancelled.",
    };
  }

  const blob = new Blob([bytes], {
    type: "application/vnd.android.package-archive",
  });
  saveFn(blob, filename);
  return {
    ok: true,
    filename,
    sizeBytes: bytes.length,
    packageId: expectedPkg,
  };
}
