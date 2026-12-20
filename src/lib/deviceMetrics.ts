/**
 * Real browser & device telemetry collector.
 * NEVER fabricates or mocks metrics. Any hardware/OS metric unavailable in the
 * browser sandbox is explicitly marked as unsupported/unavailable.
 */

export interface RealBatteryInfo {
  supported: boolean;
  levelPercent: number | null;
  charging: boolean | null;
  chargingTimeSec: number | null;
  dischargingTimeSec: number | null;
}

export interface RealStorageInfo {
  supported: boolean;
  usageBytes: number | null;
  quotaBytes: number | null;
  percentUsed: number | null;
  localStorageBytes: number;
}

export interface RealNetworkInfo {
  online: boolean;
  supported: boolean;
  effectiveType: string | null;
  downlinkMbps: number | null;
  rttMs: number | null;
  saveData: boolean | null;
}

export interface RealDeviceMetrics {
  capturedAt: number;
  battery: RealBatteryInfo;
  storage: RealStorageInfo;
  network: RealNetworkInfo;
  memoryGb: number | null;
  cpuCores: number | null;
  screen: {
    width: number;
    height: number;
    viewportWidth: number;
    viewportHeight: number;
    pixelRatio: number;
    orientation: string;
    colorScheme: "dark" | "light";
  };
  system: {
    platform: string;
    language: string;
    languages: string[];
    timezone: string;
    userAgent: string;
    touchPoints: number;
    sessionDurationSec: number;
    cookiesEnabled: boolean;
  };
  unavailableNativeMetrics: string[];
}

interface BatteryManagerLike {
  level: number;
  charging: boolean;
  chargingTime: number;
  dischargingTime: number;
}

interface NetworkInformationLike {
  effectiveType?: string;
  downlink?: number;
  rtt?: number;
  saveData?: boolean;
}

const SESSION_START_MS = Date.now();

function measureLocalStorageBytes(): number {
  try {
    let total = 0;
    for (let i = 0; i < window.localStorage.length; i++) {
      const k = window.localStorage.key(i);
      if (!k) continue;
      const v = window.localStorage.getItem(k) ?? "";
      total += (k.length + v.length) * 2;
    }
    return total;
  } catch {
    return 0;
  }
}

export function formatBytes(bytes: number | null): string {
  if (bytes === null || !Number.isFinite(bytes)) return "Unavailable";
  if (bytes < 1024) return `${bytes} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb.toFixed(1)} KB`;
  const mb = kb / 1024;
  if (mb < 1024) return `${mb.toFixed(1)} MB`;
  const gb = mb / 1024;
  return `${gb.toFixed(2)} GB`;
}

export function formatDuration(seconds: number | null): string {
  if (seconds === null || !Number.isFinite(seconds) || seconds <= 0) return "—";
  const hrs = Math.floor(seconds / 3600);
  const mins = Math.floor((seconds % 3600) / 60);
  if (hrs > 0) return `${hrs}h ${mins}m`;
  return `${mins}m`;
}

export async function collectRealDeviceMetrics(): Promise<RealDeviceMetrics> {
  const nav = navigator as Navigator & {
    getBattery?: () => Promise<BatteryManagerLike>;
    deviceMemory?: number;
    connection?: NetworkInformationLike;
    mozConnection?: NetworkInformationLike;
    webkitConnection?: NetworkInformationLike;
    userAgentData?: { platform?: string };
  };

  // Battery API (real measurement when browser exposes it)
  let battery: RealBatteryInfo = {
    supported: false,
    levelPercent: null,
    charging: null,
    chargingTimeSec: null,
    dischargingTimeSec: null,
  };
  if (typeof nav.getBattery === "function") {
    try {
      const b = await nav.getBattery();
      battery = {
        supported: true,
        levelPercent: Number.isFinite(b.level) ? Math.round(b.level * 100) : null,
        charging: Boolean(b.charging),
        chargingTimeSec:
          Number.isFinite(b.chargingTime) && b.chargingTime !== Infinity
            ? b.chargingTime
            : null,
        dischargingTimeSec:
          Number.isFinite(b.dischargingTime) && b.dischargingTime !== Infinity
            ? b.dischargingTime
            : null,
      };
    } catch {
      battery.supported = false;
    }
  }

  // Storage Estimate API (real browser quota/usage)
  const localStorageBytes = measureLocalStorageBytes();
  let storage: RealStorageInfo = {
    supported: false,
    usageBytes: null,
    quotaBytes: null,
    percentUsed: null,
    localStorageBytes,
  };
  if (nav.storage && typeof nav.storage.estimate === "function") {
    try {
      const est = await nav.storage.estimate();
      const usage = typeof est.usage === "number" ? est.usage : null;
      const quota = typeof est.quota === "number" ? est.quota : null;
      storage = {
        supported: true,
        usageBytes: usage,
        quotaBytes: quota,
        percentUsed:
          usage !== null && quota !== null && quota > 0
            ? Math.round((usage / quota) * 1000) / 10
            : null,
        localStorageBytes,
      };
    } catch {
      storage.supported = false;
    }
  }

  // Network Information API
  const conn = nav.connection || nav.mozConnection || nav.webkitConnection;
  const network: RealNetworkInfo = {
    online: navigator.onLine,
    supported: Boolean(conn),
    effectiveType: conn?.effectiveType ?? null,
    downlinkMbps: typeof conn?.downlink === "number" ? conn.downlink : null,
    rttMs: typeof conn?.rtt === "number" ? conn.rtt : null,
    saveData: typeof conn?.saveData === "boolean" ? conn.saveData : null,
  };

  const memoryGb =
    typeof nav.deviceMemory === "number" && Number.isFinite(nav.deviceMemory)
      ? nav.deviceMemory
      : null;
  const cpuCores =
    typeof nav.hardwareConcurrency === "number" && Number.isFinite(nav.hardwareConcurrency)
      ? nav.hardwareConcurrency
      : null;

  const orientation =
    window.screen.orientation?.type ||
    (window.innerWidth >= window.innerHeight ? "landscape" : "portrait");
  const colorScheme = window.matchMedia?.("(prefers-color-scheme: dark)").matches
    ? "dark"
    : "light";

  let timezone = "UTC";
  try {
    timezone = Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
  } catch {
    timezone = "UTC";
  }

  return {
    capturedAt: Date.now(),
    battery,
    storage,
    network,
    memoryGb,
    cpuCores,
    screen: {
      width: window.screen.width,
      height: window.screen.height,
      viewportWidth: window.innerWidth,
      viewportHeight: window.innerHeight,
      pixelRatio: window.devicePixelRatio || 1,
      orientation,
      colorScheme,
    },
    system: {
      platform: nav.userAgentData?.platform || navigator.platform || "Unknown",
      language: navigator.language || "en",
      languages: Array.from(navigator.languages || [navigator.language || "en"]),
      timezone,
      userAgent: navigator.userAgent,
      touchPoints: navigator.maxTouchPoints || 0,
      sessionDurationSec: Math.max(0, Math.round((Date.now() - SESSION_START_MS) / 1000)),
      cookiesEnabled: navigator.cookieEnabled,
    },
    unavailableNativeMetrics: [
      "Per-app Android screen time & usage stats (requires native UsageStatsManager)",
      "System RAM free/active breakdown (browsers only expose approximate deviceMemory)",
      "Android notification drawer & SMS inbox (requires native NotificationListenerService)",
      "OS Wi-Fi, Bluetooth, brightness, and silent-mode toggles (requires native Android bridge)",
    ],
  };
}
