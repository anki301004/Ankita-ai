import { Capacitor, registerPlugin } from "@capacitor/core";

export type RuntimePermissionKey = "microphone" | "camera" | "notifications";

export type RuntimePermissionState =
  | "granted"
  | "denied"
  | "permanently_denied"
  | "prompt"
  | "unsupported";

export interface DevicePermissionsSnapshot {
  platform: "android" | "web";
  nativeBridgeAvailable: boolean;
  sdkInt: number | null;
  microphone: RuntimePermissionState;
  camera: RuntimePermissionState;
  notifications: RuntimePermissionState;
  modifyAudioSettings: "granted" | "not_applicable";
  internet: "granted";
  checkedAt: number;
}

interface AnkitaPermissionsPayload {
  platform?: string;
  sdkInt?: number;
  microphone?: string;
  camera?: string;
  notifications?: string;
  modifyAudioSettings?: string;
  internet?: string;
}

interface AnkitaPermissionsNativePlugin {
  checkStatus(): Promise<AnkitaPermissionsPayload>;
  requestPermission(options: {
    permission: RuntimePermissionKey;
  }): Promise<AnkitaPermissionsPayload>;
  openAppSettings(): Promise<{ opened?: boolean }>;
}

const AnkitaPermissions =
  registerPlugin<AnkitaPermissionsNativePlugin>("AnkitaPermissions");

function isNativeAndroid(): boolean {
  return (
    typeof window !== "undefined" &&
    Capacitor.isNativePlatform() &&
    Capacitor.getPlatform() === "android"
  );
}

function normalizeState(value: unknown): RuntimePermissionState {
  if (value === "granted") return "granted";
  if (value === "denied") return "denied";
  if (value === "permanently_denied") return "permanently_denied";
  if (value === "prompt") return "prompt";
  return "unsupported";
}

function mapNativePayload(
  payload: AnkitaPermissionsPayload
): DevicePermissionsSnapshot {
  return {
    platform: "android",
    nativeBridgeAvailable: true,
    sdkInt: typeof payload.sdkInt === "number" ? payload.sdkInt : null,
    microphone: normalizeState(payload.microphone),
    camera: normalizeState(payload.camera),
    notifications: normalizeState(payload.notifications),
    modifyAudioSettings: "granted",
    internet: "granted",
    checkedAt: Date.now(),
  };
}

async function queryWebMediaPermission(name: "microphone" | "camera"): Promise<RuntimePermissionState> {
  if (typeof navigator === "undefined") return "unsupported";
  if (!navigator.mediaDevices?.getUserMedia) return "unsupported";
  if (!navigator.permissions?.query) return "prompt";
  try {
    const result = await navigator.permissions.query({
      name: name as PermissionName,
    });
    if (result.state === "granted") return "granted";
    if (result.state === "denied") return "permanently_denied";
    return "prompt";
  } catch {
    // Some WebViews/browsers do not support querying microphone/camera via Permissions API.
    return "prompt";
  }
}

function queryWebNotificationPermission(): RuntimePermissionState {
  if (typeof Notification === "undefined") return "unsupported";
  if (Notification.permission === "granted") return "granted";
  if (Notification.permission === "denied") return "permanently_denied";
  return "prompt";
}

export function isAndroidNativePermissionsAvailable(): boolean {
  return isNativeAndroid();
}

export async function checkDevicePermissions(): Promise<DevicePermissionsSnapshot> {
  if (isNativeAndroid()) {
    try {
      const payload = await AnkitaPermissions.checkStatus();
      return mapNativePayload(payload);
    } catch {
      // Fall through to browser checks if native plugin call fails unexpectedly.
    }
  }

  const [microphone, camera] = await Promise.all([
    queryWebMediaPermission("microphone"),
    queryWebMediaPermission("camera"),
  ]);

  return {
    platform: "web",
    nativeBridgeAvailable: false,
    sdkInt: null,
    microphone,
    camera,
    notifications: queryWebNotificationPermission(),
    modifyAudioSettings: "not_applicable",
    internet: "granted",
    checkedAt: Date.now(),
  };
}

export async function requestDevicePermission(
  permission: RuntimePermissionKey
): Promise<DevicePermissionsSnapshot> {
  if (isNativeAndroid()) {
    const payload = await AnkitaPermissions.requestPermission({ permission });
    return mapNativePayload(payload);
  }

  if (permission === "notifications") {
    if (typeof Notification !== "undefined") {
      try {
        await Notification.requestPermission();
      } catch {
        // Re-check actual status below.
      }
    }
    return checkDevicePermissions();
  }

  if (typeof navigator !== "undefined" && navigator.mediaDevices?.getUserMedia) {
    let stream: MediaStream | null = null;
    try {
      stream = await navigator.mediaDevices.getUserMedia(
        permission === "microphone" ? { audio: true } : { video: true }
      );
    } catch {
      // Re-check actual status below without pretending permission was granted.
    } finally {
      if (stream) {
        stream.getTracks().forEach((track) => track.stop());
      }
    }
  }

  return checkDevicePermissions();
}

export async function openDeviceAppSettings(): Promise<boolean> {
  if (!isNativeAndroid()) return false;
  try {
    const res = await AnkitaPermissions.openAppSettings();
    return Boolean(res.opened);
  } catch {
    return false;
  }
}
