import { apiFetch } from "./api.ts";

const LOCAL_BRIDGE_URL = "http://127.0.0.1:8765";
const LOCAL_PING_TIMEOUT_MS = 1500;
const LOCAL_EXECUTE_TIMEOUT_MS = 4500;
const MISSES_BEFORE_DISCONNECT = 2;

export type BridgeConnectionState = "connected" | "reconnecting" | "disconnected";

export type BridgeErrorCode =
  | "NONE"
  | "ELEMENT_NOT_FOUND"
  | "BRIDGE_DISCONNECTED"
  | "TIMEOUT"
  | "SECURITY_BLOCKED"
  | "NO_ACTIVE_WINDOW"
  | "ACTION_REJECTED"
  | "INVALID_INPUT"
  | "DUPLICATE_IGNORED";

export interface BridgeCommandPayload {
  id?: string;
  action: string;
  x?: number;
  y?: number;
  endX?: number;
  endY?: number;
  text?: string;
  durationMs?: number;
}

export interface BridgeDispatchResult {
  ok: boolean;
  mode: "local" | "remote" | "offline";
  errorCode: BridgeErrorCode;
  message: string;
  diagnostics?: string;
}

export interface BridgeStatusResult {
  online: boolean;
  connectionState: BridgeConnectionState;
  mode: "local" | "remote" | "offline";
  lastAck?: { status: string; errorCode?: string; message: string; at: number } | null;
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
let consecutiveLocalMisses = 0;
let lastLocalState: BridgeConnectionState = "disconnected";
let commandSeq = 0;

export function createBridgeCommandId(action: string): string {
  commandSeq += 1;
  return `cmd-${Date.now()}-${commandSeq}-${action.slice(0, 12)}`;
}

/** Pure helper for testing connection state transitions across transient misses. */
export function computeNextLocalConnectionState(
  prevState: BridgeConnectionState,
  prevMisses: number,
  pingOk: boolean
): { state: BridgeConnectionState; misses: number; online: boolean } {
  if (pingOk) {
    return { state: "connected", misses: 0, online: true };
  }
  const misses = prevMisses + 1;
  if (prevState === "disconnected") {
    return { state: "disconnected", misses, online: false };
  }
  if (misses < MISSES_BEFORE_DISCONNECT) {
    return { state: "reconnecting", misses, online: true };
  }
  return { state: "disconnected", misses, online: false };
}

export function resetBridgeClientStateForTests(): void {
  cachedLocalOnline = false;
  consecutiveLocalMisses = 0;
  lastLocalState = "disconnected";
}

export async function checkLocalCompanionBridge(): Promise<boolean> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), LOCAL_PING_TIMEOUT_MS);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/ping`, {
      method: "GET",
      signal: controller.signal,
    });
    if (!res.ok) {
      const next = computeNextLocalConnectionState(lastLocalState, consecutiveLocalMisses, false);
      lastLocalState = next.state;
      consecutiveLocalMisses = next.misses;
      cachedLocalOnline = next.online;
      return next.online;
    }
    const data = (await res.json()) as { ok?: boolean; connected?: boolean };
    const ok = Boolean(data.ok && data.connected);
    const next = computeNextLocalConnectionState(lastLocalState, consecutiveLocalMisses, ok);
    lastLocalState = next.state;
    consecutiveLocalMisses = next.misses;
    cachedLocalOnline = next.online;
    return next.online;
  } catch {
    const next = computeNextLocalConnectionState(lastLocalState, consecutiveLocalMisses, false);
    lastLocalState = next.state;
    consecutiveLocalMisses = next.misses;
    cachedLocalOnline = next.online;
    return next.online;
  } finally {
    clearTimeout(timeout);
  }
}

export async function fetchNativeDeviceTelemetry(): Promise<NativeDeviceTelemetry | null> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 1200);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/device`, {
      method: "GET",
      signal: controller.signal,
    });
    if (!res.ok) return null;
    const data = (await res.json()) as NativeDeviceTelemetry;
    if (data && data.ok && data.source === "android_native") {
      cachedLocalOnline = true;
      lastLocalState = "connected";
      consecutiveLocalMisses = 0;
      return data;
    }
    return null;
  } catch {
    return null;
  } finally {
    clearTimeout(timeout);
  }
}

export async function checkCompanionBridgeStatus(
  pairCode: string
): Promise<BridgeStatusResult> {
  // Prefer direct on-device loopback bridge (works inside Chrome on the same Android device)
  await checkLocalCompanionBridge();
  if (lastLocalState === "connected" || lastLocalState === "reconnecting") {
    return {
      online: lastLocalState === "connected",
      connectionState: lastLocalState,
      mode: "local",
      lastAck: {
        status: lastLocalState === "connected" ? "ok" : "reconnecting",
        message:
          lastLocalState === "connected"
            ? "Connected directly on-device (127.0.0.1:8765)"
            : "Reconnecting to on-device bridge (127.0.0.1:8765)...",
        at: Date.now(),
      },
    };
  }

  try {
    const res = await apiFetch(
      `/api/bridge/status?pairCode=${encodeURIComponent(pairCode)}`
    );
    if (!res.ok) {
      return { online: false, connectionState: "disconnected", mode: "offline" };
    }
    const data = (await res.json()) as {
      online?: boolean;
      lastAck?: { status: string; errorCode?: string; message: string; at: number } | null;
    };
    const isOnline = Boolean(data.online);
    return {
      online: isOnline,
      connectionState: isOnline ? "connected" : "disconnected",
      mode: isOnline ? "remote" : "offline",
      lastAck: data.lastAck ?? null,
    };
  } catch {
    return { online: false, connectionState: "disconnected", mode: "offline" };
  }
}

function normalizeErrorCode(raw?: string, ok?: boolean): BridgeErrorCode {
  if (ok) return "NONE";
  const upper = String(raw || "").toUpperCase();
  if (
    upper === "ELEMENT_NOT_FOUND" ||
    upper === "BRIDGE_DISCONNECTED" ||
    upper === "TIMEOUT" ||
    upper === "SECURITY_BLOCKED" ||
    upper === "NO_ACTIVE_WINDOW" ||
    upper === "ACTION_REJECTED" ||
    upper === "INVALID_INPUT" ||
    upper === "DUPLICATE_IGNORED"
  ) {
    return upper;
  }
  return "ACTION_REJECTED";
}

/**
 * Dispatches a phone gesture/app/settings/hardware command directly to the on-device
 * loopback bridge (127.0.0.1:8765) if active, else falls back to remote cloud bridge.
 * Always includes a unique command ID for deduplication and never fabricates success.
 */
export async function dispatchBridgeCommand(
  pairCode: string,
  payload: BridgeCommandPayload
): Promise<BridgeDispatchResult> {
  const command: BridgeCommandPayload = {
    ...payload,
    id: payload.id || createBridgeCommandId(payload.action),
  };

  if (cachedLocalOnline || lastLocalState === "reconnecting") {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), LOCAL_EXECUTE_TIMEOUT_MS);
    try {
      const res = await fetch(`${LOCAL_BRIDGE_URL}/execute`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(command),
        signal: controller.signal,
      });
      if (res.ok) {
        const data = (await res.json()) as {
          ok?: boolean;
          errorCode?: string;
          message?: string;
          diagnostics?: string;
        };
        cachedLocalOnline = true;
        lastLocalState = "connected";
        consecutiveLocalMisses = 0;
        const ok = Boolean(data.ok);
        return {
          ok,
          mode: "local",
          errorCode: normalizeErrorCode(data.errorCode, ok),
          message: data.message || (ok ? "Executed on device" : "Action failed on device"),
          diagnostics: data.diagnostics,
        };
      }
      return {
        ok: false,
        mode: "local",
        errorCode: "BRIDGE_DISCONNECTED",
        message: `Local bridge HTTP ${res.status}`,
      };
    } catch (err) {
      const isAbort = err instanceof Error && err.name === "AbortError";
      const next = computeNextLocalConnectionState(lastLocalState, consecutiveLocalMisses, false);
      lastLocalState = next.state;
      consecutiveLocalMisses = next.misses;
      cachedLocalOnline = next.online;
      if (isAbort) {
        return {
          ok: false,
          mode: "local",
          errorCode: "TIMEOUT",
          message: "Timed out waiting for Android companion response",
        };
      }
      // Fall through to remote cloud bridge only when local loopback is unreachable
    } finally {
      clearTimeout(timeout);
    }
  }

  try {
    const res = await apiFetch("/api/bridge/enqueue", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pairCode, ...command }),
    });
    if (!res.ok) {
      return {
        ok: false,
        mode: "remote",
        errorCode: "BRIDGE_DISCONNECTED",
        message: `Remote bridge HTTP ${res.status}`,
      };
    }
    const data = (await res.json()) as { ok?: boolean; online?: boolean };
    if (!data.online) {
      return {
        ok: false,
        mode: "offline",
        errorCode: "BRIDGE_DISCONNECTED",
        message: "Android companion is currently disconnected",
      };
    }
    return {
      ok: Boolean(data.ok),
      mode: "remote",
      errorCode: data.ok ? "NONE" : "ACTION_REJECTED",
      message: data.ok ? "Queued for Android companion" : "Could not queue command",
    };
  } catch {
    return {
      ok: false,
      mode: "offline",
      errorCode: "BRIDGE_DISCONNECTED",
      message: "Bridge disconnected",
    };
  }
}

export interface LiveVoiceOverlayState {
  ok: boolean;
  state: string;
  sessionActive: boolean;
  muted: boolean;
  paused: boolean;
  overlayVisible: boolean;
  overlayExpanded: boolean;
  overlayPermission: boolean;
  activeProvider: string;
  statusDetail: string;
  lastUserText: string;
  lastAssistantText: string;
  historyCount: number;
  errorMessage: string | null;
}

export async function fetchLiveVoiceOverlayState(): Promise<LiveVoiceOverlayState | null> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), LOCAL_PING_TIMEOUT_MS);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/voice-state`, {
      method: "GET",
      signal: controller.signal,
    });
    if (!res.ok) return null;
    const data = (await res.json()) as LiveVoiceOverlayState;
    return data?.ok ? data : null;
  } catch {
    return null;
  } finally {
    clearTimeout(timeout);
  }
}

export async function sendLiveVoiceOverlayControl(
  command: "start" | "mute" | "pause" | "stop" | "overlay_show" | "overlay_hide" | "end",
  lang = "en-IN"
): Promise<BridgeDispatchResult> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 3000);
  try {
    const res = await fetch(`${LOCAL_BRIDGE_URL}/voice-control`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ command, lang }),
      signal: controller.signal,
    });
    if (!res.ok) {
      return {
        ok: false,
        mode: "local",
        errorCode: "BRIDGE_DISCONNECTED",
        message: `Local voice bridge HTTP ${res.status}`,
      };
    }
    const data = (await res.json()) as { ok?: boolean; errorCode?: string; message?: string };
    const ok = Boolean(data.ok);
    return {
      ok,
      mode: "local",
      errorCode: normalizeErrorCode(data.errorCode, ok),
      message: data.message || (ok ? "Updated overlay voice session" : "Overlay command failed"),
    };
  } catch {
    return {
      ok: false,
      mode: "offline",
      errorCode: "BRIDGE_DISCONNECTED",
      message: "Android companion bridge disconnected",
    };
  } finally {
    clearTimeout(timeout);
  }
}
