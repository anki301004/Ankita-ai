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

interface AnkitaPermissionsNativePlugin {
  checkStatus(): Promise<{
    platform?: string;
    sdkInt?: number;
    microphone?: string;
    camera?: string;
    notifications?: string;
    modifyAudioSettings?: string;
    internet?: string;
  }>;
  requestPermission(options: { permission: RuntimePermissionKey }): Promise<{
    platform?: string;
    sdkInt?: number;
    microphone?: string;
    camera?: string;
    notifications?: string;
    modifyAudioSettings?: string;
    internet?: string;
  }>;
  openAppSettings(): Promise<{ opened?: boolean }>;
}

interface CapacitorGlobal {
  isNativePlatform?: () => boolean;
  getPlatform?: () => string;
  Plugins?: {
    AnkitaPermissions?: AnkitaPermissionsNativePlugin;
  };
}

function getNativePlugin(): AnkitaPermissionsNativePlugin | null {
  if (typeof window === "undefined") return null;
  const cap = (window as unknown as { Capacitor?: CapacitorGlobal }).Capacitor;
  return cap?.Plugins?.AnkitaPermissions ?? null;
}

function normalizeState(value: unknown): RuntimePermissionState {
  if (value === "granted") return "granted";
  if (value === "denied") return "denied";
  if (value === "permanently_denied") return "permanently_denied";
  if (value === "prompt") return "prompt";
  return "unsupported";
}

function mapNativePayload(
  payload: Awaited<ReturnType<AnkitaPermissionsNativePlugin["checkStatus"]>>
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
  return getNativePlugin() !== null;
}

export async function checkDevicePermissions(): Promise<DevicePermissionsSnapshot> {
  const native = getNativePlugin();
  if (native) {
    try {
      const payload = await native.checkStatus();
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
  const native = getNativePlugin();
  if (native) {
    const payload = await native.requestPermission({ permission });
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
  const native = getNativePlugin();
  if (!native) return false;
  try {
    const res = await native.openAppSettings();
    return Boolean(res.opened);
  } catch {
    return false;
  }
}
