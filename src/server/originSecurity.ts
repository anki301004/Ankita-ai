import type http from "http";

export const CAPACITOR_ANDROID_ORIGIN = "https://localhost";
export const ALLOWED_CORS_ORIGINS = new Set<string>([CAPACITOR_ANDROID_ORIGIN]);

export interface OriginPolicyConfig {
  configuredAppOrigin: string | null;
  pairedSharedOrigin: string | null;
  managedHostingProxy: boolean;
}

export interface OriginEvaluation {
  allowed: boolean;
  isCrossOriginAllowlisted: boolean;
  reason:
    | "no_origin"
    | "allowlisted_capacitor"
    | "same_origin_app_url"
    | "same_origin_forwarded_host"
    | "same_origin_host"
    | "invalid_origin"
    | "protocol_mismatch"
    | "untrusted_forwarded_host"
    | "origin_not_allowed";
}

export function normalizeOrigin(raw: string | undefined): string | null {
  const trimmed = raw?.trim();
  if (!trimmed) return null;
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;
    return parsed.origin.toLowerCase();
  } catch {
    return null;
  }
}

export function getFirstHeaderValue(value: string | string[] | undefined): string {
  const raw = Array.isArray(value) ? value[0] : value;
  if (typeof raw !== "string") return "";
  return raw.split(",")[0]?.trim() || "";
}

function derivePairedSharedOrigin(appOrigin: string | null, env: NodeJS.ProcessEnv): string | null {
  const explicit = normalizeOrigin(env.SHARED_APP_URL);
  if (explicit) return explicit;
  if (!appOrigin) return null;
  try {
    const parsed = new URL(appOrigin);
    if (parsed.protocol === "https:" && parsed.hostname.startsWith("ais-dev-") && parsed.hostname.endsWith(".run.app")) {
      return `https://ais-pre-${parsed.hostname.slice("ais-dev-".length)}${parsed.port ? `:${parsed.port}` : ""}`;
    }
  } catch {
    return null;
  }
  return null;
}

export function createOriginPolicyConfig(env: NodeJS.ProcessEnv = process.env): OriginPolicyConfig {
  const managedHostingProxy = Boolean(
    env.K_SERVICE?.trim() ||
      env.RENDER?.trim() ||
      env.TRUST_PROXY?.trim().toLowerCase() === "true"
  );
  const configuredAppOrigin = normalizeOrigin(env.APP_URL);
  return {
    configuredAppOrigin,
    pairedSharedOrigin: derivePairedSharedOrigin(configuredAppOrigin, env),
    managedHostingProxy,
  };
}

function isPrivateOrLoopbackIpv4(ip: string): boolean {
  const parts = ip.split(".");
  if (parts.length !== 4) return false;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = nums;
  if (a === 127) return true;
  if (a === 10) return true;
  if (a === 192 && b === 168) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  if (a === 169 && b === 254) return true;
  return false;
}

export function isTrustedProxyPeerIp(remoteAddress: string | undefined): boolean {
  if (!remoteAddress) return false;
  const addr = remoteAddress.trim().toLowerCase();
  if (addr === "::1") return true;
  if (addr.startsWith("::ffff:")) {
    return isPrivateOrLoopbackIpv4(addr.slice(7));
  }
  if (isPrivateOrLoopbackIpv4(addr)) return true;
  // IPv6 Unique Local Address (fc00::/7) or link-local (fe80::/10)
  if (addr.startsWith("fc") || addr.startsWith("fd") || addr.startsWith("fe80:")) {
    return true;
  }
  return false;
}

export interface OriginCheckRequest {
  headers: http.IncomingHttpHeaders;
  socket?: { remoteAddress?: string };
}

export function isTrustedProxyRequest(
  req: Pick<OriginCheckRequest, "socket">,
  config: OriginPolicyConfig
): boolean {
  if (config.managedHostingProxy) return true;
  return isTrustedProxyPeerIp(req.socket?.remoteAddress);
}

function parseForwardedProto(rawProto: string): "http:" | "https:" | null {
  const lower = rawProto.trim().toLowerCase();
  if (lower === "https") return "https:";
  if (lower === "http") return "http:";
  return null;
}

export function evaluateOrigin(
  req: OriginCheckRequest,
  originHeader: string,
  config: OriginPolicyConfig
): OriginEvaluation {
  if (!originHeader) {
    return { allowed: true, isCrossOriginAllowlisted: false, reason: "no_origin" };
  }

  let parsed: URL;
  try {
    parsed = new URL(originHeader);
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
      return { allowed: false, isCrossOriginAllowlisted: false, reason: "invalid_origin" };
    }
  } catch {
    return { allowed: false, isCrossOriginAllowlisted: false, reason: "invalid_origin" };
  }

  const normalizedOrigin = parsed.origin.toLowerCase();
  if (ALLOWED_CORS_ORIGINS.has(normalizedOrigin)) {
    return {
      allowed: true,
      isCrossOriginAllowlisted: true,
      reason: "allowlisted_capacitor",
    };
  }

  if (
    (config.configuredAppOrigin && normalizedOrigin === config.configuredAppOrigin) ||
    (config.pairedSharedOrigin && normalizedOrigin === config.pairedSharedOrigin)
  ) {
    return {
      allowed: true,
      isCrossOriginAllowlisted: false,
      reason: "same_origin_app_url",
    };
  }

  const originHost = parsed.host.toLowerCase();
  const hostHeader = getFirstHeaderValue(req.headers.host).toLowerCase();
  const forwardedHost = getFirstHeaderValue(req.headers["x-forwarded-host"]).toLowerCase();
  const rawForwardedProto = getFirstHeaderValue(req.headers["x-forwarded-proto"]);
  const forwardedProto = rawForwardedProto ? parseForwardedProto(rawForwardedProto) : null;
  const trustedProxy = isTrustedProxyRequest(req, config);

  if (forwardedHost && originHost === forwardedHost) {
    if (!trustedProxy) {
      return {
        allowed: false,
        isCrossOriginAllowlisted: false,
        reason: "untrusted_forwarded_host",
      };
    }
    if (rawForwardedProto && (!forwardedProto || forwardedProto !== parsed.protocol)) {
      return { allowed: false, isCrossOriginAllowlisted: false, reason: "protocol_mismatch" };
    }
    return {
      allowed: true,
      isCrossOriginAllowlisted: false,
      reason: "same_origin_forwarded_host",
    };
  }

  if (hostHeader && originHost === hostHeader) {
    if (trustedProxy && rawForwardedProto && (!forwardedProto || forwardedProto !== parsed.protocol)) {
      return { allowed: false, isCrossOriginAllowlisted: false, reason: "protocol_mismatch" };
    }
    return {
      allowed: true,
      isCrossOriginAllowlisted: false,
      reason: "same_origin_host",
    };
  }

  return { allowed: false, isCrossOriginAllowlisted: false, reason: "origin_not_allowed" };
}

export function isAllowedWebSocketOrigin(
  req: OriginCheckRequest,
  config: OriginPolicyConfig
): OriginEvaluation {
  const originHeader = typeof req.headers.origin === "string" ? req.headers.origin : "";
  return evaluateOrigin(req, originHeader, config);
}
