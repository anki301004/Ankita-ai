const LOCAL_BRIDGE_URL = "http://127.0.0.1:8765";

export interface BridgeCommandPayload {
  action: string;
  x?: number;
  y?: number;
  endX?: number;
  endY?: number;
  text?: string;
  durationMs?: number;
}

export interface BridgeStatusResult {
  online: boolean;
  mode: "local" | "remote" | "offline";
  lastAck?: { status: string; message: string; at: number } | null;
}

export interface NativeDeviceTelemetry {
  ok: boolean;
  source: "android_native";
  model: string;
  androidVersion: string;
  batteryPercent: number | null;
  charging: boolean;
  temperatureC: number | null;
  ramTotalGb: number;
  ramUsedGb: number;
  storageTotalGb: number;
  storageFreeGb: number;
  network: string;
  activePackage: string | null;
  screen: string;
  flashlightOn: boolean;
}

let cachedLocalOnline = false;

export async function checkLocalCompanionBridge(): Promise<boolean> {
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), 750);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/ping`, {
      method: "GET",
      signal: controller.signal,
    });
    if (!res.ok) {
      cachedLocalOnline = false;
      return false;
    }
    const data = (await res.json()) as { ok?: boolean; connected?: boolean };
    cachedLocalOnline = Boolean(data.ok && data.connected);
    return cachedLocalOnline;
  } catch {
    cachedLocalOnline = false;
    return false;
  } finally {
    window.clearTimeout(timeout);
  }
}

export async function fetchNativeDeviceTelemetry(): Promise<NativeDeviceTelemetry | null> {
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), 850);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/device`, {
      method: "GET",
      signal: controller.signal,
    });
    if (!res.ok) return null;
    const data = (await res.json()) as NativeDeviceTelemetry;
    if (data && data.ok && data.source === "android_native") {
      cachedLocalOnline = true;
      return data;
    }
    return null;
  } catch {
    return null;
  } finally {
    window.clearTimeout(timeout);
  }
}

export async function checkCompanionBridgeStatus(
  pairCode: string
): Promise<BridgeStatusResult> {
  // Prefer direct on-device loopback bridge (works inside Chrome on the same Android phone)
  const localOk = await checkLocalCompanionBridge();
  if (localOk) {
    return {
      online: true,
      mode: "local",
      lastAck: {
        status: "ok",
        message: "Connected directly on-device (127.0.0.1:8765)",
        at: Date.now(),
      },
    };
  }

  try {
    const res = await fetch(
      `/api/bridge/status?pairCode=${encodeURIComponent(pairCode)}`
    );
    if (!res.ok) return { online: false, mode: "offline" };
    const data = (await res.json()) as {
      online?: boolean;
      lastAck?: { status: string; message: string; at: number } | null;
    };
    return {
      online: Boolean(data.online),
      mode: data.online ? "remote" : "offline",
      lastAck: data.lastAck ?? null,
    };
  } catch {
    return { online: false, mode: "offline" };
  }
}

/**
 * Dispatches a phone gesture/app/settings/hardware command directly to the on-device
 * loopback bridge (127.0.0.1:8765) if active, else falls back to remote cloud bridge.
 */
export async function dispatchBridgeCommand(
  pairCode: string,
  payload: BridgeCommandPayload
): Promise<void> {
  if (cachedLocalOnline) {
    try {
      const res = await fetch(`${LOCAL_BRIDGE_URL}/execute`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (res.ok) return;
    } catch {
      cachedLocalOnline = false;
    }
  }

  await fetch("/api/bridge/enqueue", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ pairCode, ...payload }),
  }).catch(() => undefined);
}
