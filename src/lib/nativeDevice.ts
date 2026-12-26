import { Capacitor, registerPlugin } from "@capacitor/core";

export interface NativeDeviceStatus {
  platform: "android" | "web";
  nativeBridgeAvailable: boolean;
  sdkInt: number | null;
  accessibilityEnabled: boolean;
  activePackage: string | null;
  // Floating overlay (independent of microphone / WakeWordService)
  overlayPermissionGranted: boolean;
  overlayServiceRunning: boolean;
  overlayVisible: boolean;
  overlayExpanded: boolean;
  overlayStatusMessage: string;
  overlayLastError: string | null;
  // Wake-word standby (independent of FloatingOverlayService)
  recordAudioGranted: boolean;
  wakeServiceRunning: boolean;
  wakeEngineState: string;
  wakeModelInstalled: boolean;
  /** Always false unless a real offline keyword inference engine + model are running. */
  wakeDetectionOperational: boolean;
  wakeStatusMessage: string;
  wakeLastError: string | null;
  muted: boolean;
  paused: boolean;
  batteryOptimizationIgnored: boolean;
  checkedAt: number;
}

export interface NativeDeviceActionPayload {
  action: string;
  text?: string;
  x?: number;
  y?: number;
  endX?: number;
  endY?: number;
  durationMs?: number;
}

export interface NativeDeviceActionResult {
  ok: boolean;
  errorCode: string;
  message: string;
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

export type OverlayControlCommand =
  | "show"
  | "hide"
  | "expand"
  | "collapse"
  | "toggle_mute"
  | "toggle_pause";

interface AnkitaDeviceNativePlugin {
  getStatus(): Promise<Record<string, unknown>>;
  getDeviceTelemetry(): Promise<Record<string, unknown>>;
  executeAction(payload: NativeDeviceActionPayload): Promise<Record<string, unknown>>;
  openAccessibilitySettings(): Promise<{ opened?: boolean }>;
  openOverlaySettings(): Promise<{ opened?: boolean }>;
  openBatteryOptimizationSettings(): Promise<{ opened?: boolean }>;
  startWakeWordService(): Promise<Record<string, unknown>>;
  stopWakeWordService(): Promise<Record<string, unknown>>;
  showOverlay(): Promise<Record<string, unknown>>;
  hideOverlay(): Promise<Record<string, unknown>>;
  getVoiceOverlayState(): Promise<Record<string, unknown>>;
  controlVoiceOverlay(payload: { command: OverlayControlCommand }): Promise<Record<string, unknown>>;
}

const AnkitaDevice = registerPlugin<AnkitaDeviceNativePlugin>("AnkitaDevice");

function isNativeAndroid(): boolean {
  try {
    return (
      typeof window !== "undefined" &&
      Capacitor.isNativePlatform() &&
      Capacitor.getPlatform() === "android"
    );
  } catch {
    return false;
  }
}

export function isAndroidNativeDeviceAvailable(): boolean {
  return isNativeAndroid();
}

export function createWebFallbackDeviceStatus(checkedAt = Date.now()): NativeDeviceStatus {
  return {
    platform: "web",
    nativeBridgeAvailable: false,
    sdkInt: null,
    accessibilityEnabled: false,
    activePackage: null,
    overlayPermissionGranted: false,
    overlayServiceRunning: false,
    overlayVisible: false,
    overlayExpanded: false,
    overlayStatusMessage: "Floating orb is available inside the Android APK.",
    overlayLastError: null,
    recordAudioGranted: false,
    wakeServiceRunning: false,
    wakeEngineState: "DISABLED",
    wakeModelInstalled: false,
    wakeDetectionOperational: false,
    wakeStatusMessage: "Background wake-word standby is available inside the Android APK.",
    wakeLastError: null,
    muted: false,
    paused: false,
    batteryOptimizationIgnored: false,
    checkedAt,
  };
}

export function normalizeNativeDeviceStatus(
  raw: Record<string, unknown> | null | undefined,
  checkedAt = Date.now()
): NativeDeviceStatus {
  if (!raw || typeof raw !== "object") {
    return createWebFallbackDeviceStatus(checkedAt);
  }
  const sdk = typeof raw.sdkInt === "number" && Number.isFinite(raw.sdkInt) ? raw.sdkInt : null;
  const activePkg =
    typeof raw.activePackage === "string" && raw.activePackage.trim().length > 0
      ? raw.activePackage.trim()
      : null;

  const wakeServiceRunning = Boolean(raw.wakeServiceRunning);
  const wakeModelInstalled = Boolean(raw.wakeModelInstalled);
  // Strict truthfulness guard: detection can never be operational without both a running service and an installed model.
  const wakeDetectionOperational =
    wakeServiceRunning && wakeModelInstalled && Boolean(raw.wakeDetectionOperational);

  const overlayVisible = Boolean(raw.overlayVisible);
  const overlayServiceRunning =
    Boolean(raw.overlayServiceRunning) || overlayVisible;

  return {
    platform: raw.platform === "android" ? "android" : "web",
    nativeBridgeAvailable: raw.platform === "android",
    sdkInt: sdk,
    accessibilityEnabled: Boolean(raw.accessibilityEnabled),
    activePackage: activePkg,
    overlayPermissionGranted: Boolean(raw.overlayPermissionGranted),
    overlayServiceRunning,
    overlayVisible,
    overlayExpanded: overlayVisible && Boolean(raw.overlayExpanded),
    overlayStatusMessage:
      typeof raw.overlayStatusMessage === "string" && raw.overlayStatusMessage.trim().length > 0
        ? raw.overlayStatusMessage
        : overlayVisible
          ? "Visible"
          : "Hidden",
    overlayLastError:
      typeof raw.overlayLastError === "string" && raw.overlayLastError.trim().length > 0
        ? raw.overlayLastError.trim()
        : null,
    recordAudioGranted: Boolean(raw.recordAudioGranted),
    wakeServiceRunning,
    wakeEngineState: typeof raw.wakeEngineState === "string" ? raw.wakeEngineState : "DISABLED",
    wakeModelInstalled,
    wakeDetectionOperational,
    wakeStatusMessage:
      typeof raw.wakeStatusMessage === "string" && raw.wakeStatusMessage.trim().length > 0
        ? raw.wakeStatusMessage
        : "Stopped",
    wakeLastError:
      typeof raw.wakeLastError === "string" && raw.wakeLastError.trim().length > 0
        ? raw.wakeLastError.trim()
        : null,
    muted: Boolean(raw.muted),
    paused: Boolean(raw.paused),
    batteryOptimizationIgnored: Boolean(raw.batteryOptimizationIgnored),
    checkedAt,
  };
}

export function getOverlayDisplayState(status: NativeDeviceStatus | null): {
  label: string;
  active: boolean;
} {
  if (!status?.nativeBridgeAvailable) {
    return { label: "Android APK only", active: false };
  }
  if (!status.overlayPermissionGranted) {
    return { label: "Permission needed", active: false };
  }
  if (status.overlayVisible) {
    return { label: status.overlayExpanded ? "Visible (Expanded)" : "Visible", active: true };
  }
  if (status.overlayServiceRunning) {
    return { label: "Starting", active: false };
  }
  return { label: "Permitted (Hidden)", active: false };
}

export function getWakeWordDisplayState(status: NativeDeviceStatus | null): {
  label: string;
  active: boolean;
} {
  if (!status?.nativeBridgeAvailable) {
    return { label: "Android APK only", active: false };
  }
  if (!status.recordAudioGranted && !status.wakeServiceRunning) {
    return { label: "Mic permission needed", active: false };
  }
  if (!status.wakeServiceRunning) {
    return {
      label: status.wakeModelInstalled ? "Stopped (Model found)" : "Stopped",
      active: false,
    };
  }
  if (status.wakeDetectionOperational) {
    return { label: "Listening (Active)", active: true };
  }
  if (status.wakeModelInstalled) {
    return { label: "Running · Inference Pending", active: false };
  }
  return { label: "Running · No Model", active: false };
}

export function normalizeNativeActionResult(
  raw: Record<string, unknown> | null | undefined
): NativeDeviceActionResult {
  if (!raw || typeof raw !== "object") {
    return {
      ok: false,
      errorCode: "BRIDGE_UNAVAILABLE",
      message: "Internal Android device bridge did not return a response.",
    };
  }
  return {
    ok: Boolean(raw.ok),
    errorCode: typeof raw.errorCode === "string" ? raw.errorCode : raw.ok ? "NONE" : "ERROR",
    message:
      typeof raw.message === "string" && raw.message.trim().length > 0
        ? raw.message
        : raw.ok
          ? "Action executed."
          : "Action could not be completed.",
  };
}

export function normalizeNativeTelemetry(
  raw: Record<string, unknown> | null | undefined
): NativeDeviceTelemetry | null {
  if (!raw || typeof raw !== "object" || !raw.ok) {
    return null;
  }
  const numOrZero = (v: unknown) =>
    typeof v === "number" && Number.isFinite(v) ? v : 0;
  const numOrNull = (v: unknown) =>
    typeof v === "number" && Number.isFinite(v) ? v : null;

  return {
    ok: true,
    source: "android_native",
    model: typeof raw.model === "string" ? raw.model : "Android Device",
    androidVersion: typeof raw.androidVersion === "string" ? raw.androidVersion : "",
    batteryPercent: numOrNull(raw.batteryPercent),
    charging: Boolean(raw.charging),
    temperatureC: numOrNull(raw.temperatureC),
    ramTotalGb: numOrZero(raw.ramTotalGb),
    ramUsedGb: numOrZero(raw.ramUsedGb),
    storageTotalGb: numOrZero(raw.storageTotalGb),
    storageFreeGb: numOrZero(raw.storageFreeGb),
    network: typeof raw.network === "string" ? raw.network : "Unknown",
    activePackage:
      typeof raw.activePackage === "string" && raw.activePackage.trim().length > 0
        ? raw.activePackage.trim()
        : null,
    screen: typeof raw.screen === "string" ? raw.screen : "",
    flashlightOn: Boolean(raw.flashlightOn),
  };
}

export async function getNativeDeviceStatus(): Promise<NativeDeviceStatus> {
  if (!isNativeAndroid()) {
    return createWebFallbackDeviceStatus();
  }
  try {
    const raw = await AnkitaDevice.getStatus();
    return normalizeNativeDeviceStatus(raw);
  } catch {
    return createWebFallbackDeviceStatus();
  }
}

export async function getNativeDeviceTelemetry(): Promise<NativeDeviceTelemetry | null> {
  if (!isNativeAndroid()) {
    return null;
  }
  try {
    const raw = await AnkitaDevice.getDeviceTelemetry();
    return normalizeNativeTelemetry(raw);
  } catch {
    return null;
  }
}

export async function executeNativeDeviceAction(
  payload: NativeDeviceActionPayload
): Promise<NativeDeviceActionResult> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      errorCode: "NOT_NATIVE_ANDROID",
      message: "Built-in Android device control is only available inside the Android APK.",
    };
  }
  try {
    const raw = await AnkitaDevice.executeAction(payload);
    return normalizeNativeActionResult(raw);
  } catch (err) {
    return {
      ok: false,
      errorCode: "PLUGIN_ERROR",
      message: err instanceof Error ? err.message : "Failed to run native Android action.",
    };
  }
}

export async function openNativeAccessibilitySettings(): Promise<boolean> {
  if (!isNativeAndroid()) return false;
  try {
    const res = await AnkitaDevice.openAccessibilitySettings();
    return Boolean(res?.opened);
  } catch {
    return false;
  }
}

export async function openNativeOverlaySettings(): Promise<boolean> {
  if (!isNativeAndroid()) return false;
  try {
    const res = await AnkitaDevice.openOverlaySettings();
    return Boolean(res?.opened);
  } catch {
    return false;
  }
}

export async function openNativeBatteryOptimizationSettings(): Promise<boolean> {
  if (!isNativeAndroid()) return false;
  try {
    const res = await AnkitaDevice.openBatteryOptimizationSettings();
    return Boolean(res?.opened);
  } catch {
    return false;
  }
}

export async function startNativeWakeWordService(): Promise<{
  ok: boolean;
  message: string;
  status: NativeDeviceStatus;
}> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      message: "Background wake-word service is only available inside the Android APK.",
      status: createWebFallbackDeviceStatus(),
    };
  }
  try {
    const raw = await AnkitaDevice.startWakeWordService();
    return {
      ok: Boolean(raw?.ok),
      message: typeof raw?.message === "string" ? raw.message : "Updated wake-word service.",
      status: normalizeNativeDeviceStatus(raw),
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Could not start wake-word service.",
      status: createWebFallbackDeviceStatus(),
    };
  }
}

export async function stopNativeWakeWordService(): Promise<{
  ok: boolean;
  message: string;
  status: NativeDeviceStatus;
}> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      message: "Background wake-word service is only available inside the Android APK.",
      status: createWebFallbackDeviceStatus(),
    };
  }
  try {
    const raw = await AnkitaDevice.stopWakeWordService();
    return {
      ok: Boolean(raw?.ok),
      message: typeof raw?.message === "string" ? raw.message : "Stopped wake-word service.",
      status: normalizeNativeDeviceStatus(raw),
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Could not stop wake-word service.",
      status: createWebFallbackDeviceStatus(),
    };
  }
}

export async function showNativeVoiceOverlay(): Promise<{
  ok: boolean;
  message: string;
  status: NativeDeviceStatus;
}> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      message: "Floating voice orb is only available inside the Android APK.",
      status: createWebFallbackDeviceStatus(),
    };
  }
  try {
    const raw = await AnkitaDevice.showOverlay();
    return {
      ok: Boolean(raw?.ok),
      message: typeof raw?.message === "string" ? raw.message : "Overlay updated.",
      status: normalizeNativeDeviceStatus(raw),
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Could not show floating voice orb.",
      status: createWebFallbackDeviceStatus(),
    };
  }
}

export async function hideNativeVoiceOverlay(): Promise<{
  ok: boolean;
  message: string;
  status: NativeDeviceStatus;
}> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      message: "Floating voice orb is only available inside the Android APK.",
      status: createWebFallbackDeviceStatus(),
    };
  }
  try {
    const raw = await AnkitaDevice.hideOverlay();
    return {
      ok: Boolean(raw?.ok),
      message: typeof raw?.message === "string" ? raw.message : "Overlay hidden.",
      status: normalizeNativeDeviceStatus(raw),
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Could not hide floating voice orb.",
      status: createWebFallbackDeviceStatus(),
    };
  }
}

export async function controlNativeVoiceOverlay(
  command: OverlayControlCommand
): Promise<{
  ok: boolean;
  message: string;
  status: NativeDeviceStatus;
}> {
  if (!isNativeAndroid()) {
    return {
      ok: false,
      message: "Floating voice orb is only available inside the Android APK.",
      status: createWebFallbackDeviceStatus(),
    };
  }
  try {
    const raw = await AnkitaDevice.controlVoiceOverlay({ command });
    return {
      ok: Boolean(raw?.ok),
      message: typeof raw?.message === "string" ? raw.message : "Overlay command processed.",
      status: normalizeNativeDeviceStatus(raw),
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Could not control floating voice orb.",
      status: createWebFallbackDeviceStatus(),
    };
  }
}
