import React, { useCallback, useEffect, useState } from "react";
import {
  Accessibility,
  BatteryCharging,
  Bell,
  Camera,
  ExternalLink,
  Globe,
  Layers,
  Mic,
  Monitor,
  Radio,
  RefreshCw,
  ShieldCheck,
  Volume2,
} from "lucide-react";
import {
  checkDevicePermissions,
  openDeviceAppSettings,
  requestDevicePermission,
  type DevicePermissionsSnapshot,
  type RuntimePermissionKey,
  type RuntimePermissionState,
} from "../lib/devicePermissions";
import {
  getNativeDeviceStatus,
  getOverlayDisplayState,
  getWakeWordDisplayState,
  hideNativeVoiceOverlay,
  openNativeAccessibilitySettings,
  openNativeBatteryOptimizationSettings,
  openNativeOverlaySettings,
  showNativeVoiceOverlay,
  startNativeWakeWordService,
  stopNativeWakeWordService,
  type NativeDeviceStatus,
} from "../lib/nativeDevice";

interface PermissionsSectionProps {
  onNotify: (msg: string) => void;
}

const RUNTIME_PERMISSION_ITEMS: Array<{
  key: RuntimePermissionKey;
  title: string;
  androidName: string;
  whyNeeded: string;
  usedBy: string;
  icon: React.ComponentType<{ className?: string }>;
}> = [
  {
    key: "microphone",
    title: "Microphone",
    androidName: "RECORD_AUDIO",
    whyNeeded:
      "Needed so you can talk to Ankita using voice chat, Talk Live, speech recognition, and the \"Ankita\" wake word. The mic stays off unless you activate a voice feature.",
    usedBy: "Chat voice input, Talk Live, Wake Word",
    icon: Mic,
  },
  {
    key: "camera",
    title: "Camera",
    androidName: "CAMERA",
    whyNeeded:
      "Needed only when you open the camera inside Vision Lab or share a live camera feed during Talk Live so Ankita can read notes, diagrams, or textbooks.",
    usedBy: "Vision Lab camera OCR, Talk Live camera",
    icon: Camera,
  },
  {
    key: "notifications",
    title: "Notifications",
    androidName: "POST_NOTIFICATIONS",
    whyNeeded:
      "Needed to alert you when study alarms, Pomodoro timers, or reminders become due while you are in another screen or app.",
    usedBy: "Alarms, Reminders, Study timers",
    icon: Bell,
  },
];

function statusLabel(state: RuntimePermissionState): string {
  switch (state) {
    case "granted":
      return "Allowed";
    case "denied":
      return "Denied";
    case "permanently_denied":
      return "Denied (Settings required)";
    case "prompt":
      return "Not requested yet";
    default:
      return "Unsupported";
  }
}

function statusBadgeClass(state: RuntimePermissionState): string {
  switch (state) {
    case "granted":
      return "bg-emerald-500/12 text-emerald-700 border-emerald-500/25 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-400/25";
    case "denied":
    case "permanently_denied":
      return "bg-rose-500/12 text-rose-700 border-rose-500/25 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-400/25";
    case "prompt":
      return "bg-[#EDF0F4] text-[#525C6E] border-[#DDE2E8] dark:bg-[#121A2B] dark:text-[#94A3B8] dark:border-[#1E2940]";
    default:
      return "bg-amber-500/12 text-amber-700 border-amber-500/25 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-400/25";
  }
}

export function PermissionsSection({ onNotify }: PermissionsSectionProps) {
  const [snapshot, setSnapshot] = useState<DevicePermissionsSnapshot | null>(null);
  const [nativeStatus, setNativeStatus] = useState<NativeDeviceStatus | null>(null);
  const [busyControl, setBusyControl] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [requestingKey, setRequestingKey] = useState<RuntimePermissionKey | null>(null);
  const [pendingExplainKey, setPendingExplainKey] = useState<RuntimePermissionKey | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    try {
      const [next, dev] = await Promise.all([
        checkDevicePermissions(),
        getNativeDeviceStatus(),
      ]);
      setSnapshot(next);
      setNativeStatus(dev);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();

    const handleRefresh = () => {
      void refresh();
    };
    const handleVisibility = () => {
      if (document.visibilityState === "visible") {
        void refresh();
      }
    };

    window.addEventListener("ankita-permissions-refresh", handleRefresh);
    window.addEventListener("ankita-device-status-changed", handleRefresh);
    window.addEventListener("focus", handleRefresh);
    document.addEventListener("visibilitychange", handleVisibility);

    return () => {
      window.removeEventListener("ankita-permissions-refresh", handleRefresh);
      window.removeEventListener("ankita-device-status-changed", handleRefresh);
      window.removeEventListener("focus", handleRefresh);
      document.removeEventListener("visibilitychange", handleVisibility);
    };
  }, [refresh]);

  const handleConfirmRequest = async (key: RuntimePermissionKey, title: string) => {
    setPendingExplainKey(null);
    setRequestingKey(key);
    try {
      const updated = await requestDevicePermission(key);
      setSnapshot(updated);
      const state = updated[key];
      if (state === "granted") {
        onNotify(`${title} permission allowed.`);
      } else if (state === "permanently_denied") {
        onNotify(`${title} is blocked. Open Android Settings to enable it.`);
      } else if (state === "denied") {
        onNotify(`${title} permission was denied.`);
      } else {
        onNotify(`${title} status updated: ${statusLabel(state)}.`);
      }
    } finally {
      setRequestingKey(null);
    }
  };

  const handleOpenSettings = async () => {
    const opened = await openDeviceAppSettings();
    if (!opened) {
      onNotify("Open your device or browser site settings to change blocked permissions.");
    }
  };

  const handleToggleWakeService = async () => {
    if (!nativeStatus?.nativeBridgeAvailable) return;
    setBusyControl("wake");
    try {
      const res = nativeStatus.wakeServiceRunning
        ? await stopNativeWakeWordService()
        : await startNativeWakeWordService();
      setNativeStatus(res.status);
      onNotify(res.message);
    } finally {
      setBusyControl(null);
    }
  };

  const handleToggleOverlay = async () => {
    if (!nativeStatus?.nativeBridgeAvailable) return;
    setBusyControl("overlay");
    try {
      const res =
        nativeStatus.overlayVisible || nativeStatus.overlayServiceRunning
          ? await hideNativeVoiceOverlay()
          : await showNativeVoiceOverlay();
      setNativeStatus(res.status);
      onNotify(res.message);
    } finally {
      setBusyControl(null);
    }
  };

  const overlayDisplay = getOverlayDisplayState(nativeStatus);
  const wakeDisplay = getWakeWordDisplayState(nativeStatus);

  return (
    <div className="space-y-5">
      <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-start gap-2.5">
            <ShieldCheck className="mt-0.5 h-5 w-5 shrink-0 text-[#0F5C6E] dark:text-[#22D3EE]" />
            <div>
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                App Permissions
              </h2>
              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                {snapshot?.nativeBridgeAvailable
                  ? `Live Android permission status${snapshot.sdkInt ? ` (API ${snapshot.sdkInt})` : ""}. Permissions are never requested on startup.`
                  : "Live browser permission status. On the Android APK, this panel reads real Android OS permission states."}
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2">
            {snapshot?.nativeBridgeAvailable && (
              <button
                type="button"
                onClick={() => void handleOpenSettings()}
                className="inline-flex min-h-[36px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] transition-colors hover:border-[#0F5C6E] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>Android Settings</span>
              </button>
            )}
            <button
              type="button"
              onClick={() => void refresh()}
              disabled={loading}
              className="inline-flex min-h-[36px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] transition-colors hover:border-[#0F5C6E] disabled:opacity-60 dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
              <span>Refresh</span>
            </button>
          </div>
        </div>

        <div className="mt-4 divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
          {RUNTIME_PERMISSION_ITEMS.map((item) => {
            const Icon = item.icon;
            const state: RuntimePermissionState = snapshot ? snapshot[item.key] : "prompt";
            const isExplaining = pendingExplainKey === item.key;
            const isRequesting = requestingKey === item.key;
            const canRequest =
              state === "prompt" || state === "denied";
            const isBlocked = state === "permanently_denied";

            return (
              <div key={item.key} className="py-4">
                <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                  <div className="flex items-start gap-3">
                    <div className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                      <Icon className="h-4 w-4" />
                    </div>
                    <div>
                      <div className="flex flex-wrap items-center gap-2">
                        <h3 className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                          {item.title}
                        </h3>
                        <span
                          className={`inline-flex items-center rounded-md border px-2 py-0.5 text-[11px] font-medium ${statusBadgeClass(state)}`}
                        >
                          {loading && !snapshot ? "Checking..." : statusLabel(state)}
                        </span>
                      </div>
                      <p className="mt-1 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                        {item.usedBy}
                        <span className="ml-2 font-mono text-[10px] opacity-75">
                          {item.androidName}
                        </span>
                      </p>
                    </div>
                  </div>

                  <div className="flex shrink-0 items-center gap-2 pl-12 sm:pl-0">
                    {state === "granted" && (
                      <span className="text-xs font-medium text-emerald-700 dark:text-emerald-300">
                        Active
                      </span>
                    )}

                    {canRequest && !isExplaining && (
                      <button
                        type="button"
                        disabled={isRequesting}
                        onClick={() => setPendingExplainKey(item.key)}
                        className="inline-flex min-h-[36px] items-center rounded-lg bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white transition-colors hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#22D3EE] dark:text-[#05070D] dark:hover:bg-[#67E8F9]"
                      >
                        {isRequesting ? "Requesting..." : "Allow"}
                      </button>
                    )}

                    {isBlocked && (
                      snapshot?.nativeBridgeAvailable ? (
                        <button
                          type="button"
                          onClick={() => void handleOpenSettings()}
                          className="inline-flex min-h-[36px] items-center gap-1.5 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3.5 text-xs font-semibold text-rose-700 transition-colors hover:bg-rose-500/20 dark:border-rose-400/30 dark:bg-rose-500/15 dark:text-rose-300"
                        >
                          <ExternalLink className="h-3.5 w-3.5" />
                          <span>Open Android Settings</span>
                        </button>
                      ) : (
                        <span className="text-[11px] font-medium text-rose-700 dark:text-rose-300">
                          Enable in browser site settings
                        </span>
                      )
                    )}
                  </div>
                </div>

                {isExplaining && (
                  <div className="mt-3 ml-12 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3.5 dark:border-[#1E2940] dark:bg-[#05070D]">
                    <p className="text-xs leading-relaxed text-[#141923] dark:text-[#EDF2FA]">
                      <span className="font-semibold">Why Ankita needs {item.title}: </span>
                      {item.whyNeeded}
                    </p>
                    <div className="mt-3 flex flex-wrap items-center gap-2">
                      <button
                        type="button"
                        onClick={() => void handleConfirmRequest(item.key, item.title)}
                        className="inline-flex min-h-[34px] items-center rounded-lg bg-[#0F5C6E] px-3 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#22D3EE] dark:text-[#05070D] dark:hover:bg-[#67E8F9]"
                      >
                        Continue &amp; Allow
                      </button>
                      <button
                        type="button"
                        onClick={() => setPendingExplainKey(null)}
                        className="inline-flex min-h-[34px] items-center rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                      >
                        Cancel
                      </button>
                    </div>
                  </div>
                )}
              </div>
            );
          })}
        </div>
      </section>

      <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
        <div className="flex flex-col gap-1">
          <h3 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
            Integrated Device Capabilities
          </h3>
          <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
            Built directly into ANKITA Student AI Assistant — no separate Companion App required.
            {!nativeStatus?.nativeBridgeAvailable && " Available inside the Android APK."}
          </p>
        </div>

        <div className="mt-3 divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
          {/* Accessibility Gesture Control */}
          <div className="flex flex-col gap-3 py-3.5 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex items-start gap-3">
              <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                <Accessibility className="h-4 w-4" />
              </div>
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Accessibility Gesture Control
                  </p>
                  <span
                    className={`inline-flex items-center rounded-md border px-2 py-0.5 text-[10px] font-medium ${
                      nativeStatus?.accessibilityEnabled
                        ? statusBadgeClass("granted")
                        : statusBadgeClass("prompt")
                    }`}
                  >
                    {nativeStatus?.nativeBridgeAvailable
                      ? nativeStatus.accessibilityEnabled
                        ? "Enabled"
                        : "Off"
                      : "Android APK only"}
                  </span>
                </div>
                <p className="mt-0.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Enables taps, swipes, scrolling, and navigation. Password, OTP, banking, and permission dialogs are strictly blocked.
                </p>
              </div>
            </div>
            {nativeStatus?.nativeBridgeAvailable && (
              <button
                type="button"
                onClick={() => void openNativeAccessibilitySettings()}
                className="inline-flex min-h-[34px] shrink-0 items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>{nativeStatus.accessibilityEnabled ? "Manage" : "Enable"}</span>
              </button>
            )}
          </div>

          {/* Floating Voice Overlay */}
          <div className="flex flex-col gap-3 py-3.5 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex items-start gap-3">
              <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                <Layers className="h-4 w-4" />
              </div>
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Floating Voice Overlay
                  </p>
                  <span
                    className={`inline-flex items-center rounded-md border px-2 py-0.5 text-[10px] font-medium ${
                      overlayDisplay.active
                        ? statusBadgeClass("granted")
                        : statusBadgeClass("prompt")
                    }`}
                  >
                    {overlayDisplay.label}
                  </span>
                </div>
                <p className="mt-0.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Draggable edge-snapping orb to reopen or control ANKITA from any app. Works independently — no microphone permission required.
                  <span className="ml-2 font-mono text-[10px] opacity-75">SYSTEM_ALERT_WINDOW</span>
                </p>
                {nativeStatus?.nativeBridgeAvailable && nativeStatus.overlayLastError && (
                  <p className="mt-1 text-[11px] text-amber-700 dark:text-amber-300">
                    {nativeStatus.overlayLastError}
                  </p>
                )}
              </div>
            </div>
            {nativeStatus?.nativeBridgeAvailable && (
              <div className="flex shrink-0 items-center gap-2">
                {!nativeStatus.overlayPermissionGranted ? (
                  <button
                    type="button"
                    onClick={() => void openNativeOverlaySettings()}
                    className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
                  >
                    <ExternalLink className="h-3.5 w-3.5" />
                    <span>Allow Overlay</span>
                  </button>
                ) : (
                  <button
                    type="button"
                    disabled={busyControl === "overlay"}
                    onClick={() => void handleToggleOverlay()}
                    className="inline-flex min-h-[34px] items-center rounded-lg bg-[#0F5C6E] px-3 text-xs font-semibold text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#22D3EE] dark:text-[#05070D] dark:hover:bg-[#67E8F9]"
                  >
                    {nativeStatus.overlayVisible || nativeStatus.overlayServiceRunning
                      ? "Hide Orb"
                      : "Show Orb"}
                  </button>
                )}
              </div>
            )}
          </div>

          {/* Background Wake Word */}
          <div className="flex flex-col gap-3 py-3.5 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex items-start gap-3">
              <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                <Radio className="h-4 w-4" />
              </div>
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Background Wake Word Service
                  </p>
                  <span
                    className={`inline-flex items-center rounded-md border px-2 py-0.5 text-[10px] font-medium ${
                      wakeDisplay.active
                        ? statusBadgeClass("granted")
                        : statusBadgeClass("prompt")
                    }`}
                  >
                    {wakeDisplay.label}
                  </span>
                </div>
                <p className="mt-0.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  {nativeStatus?.nativeBridgeAvailable
                    ? nativeStatus.wakeStatusMessage
                    : "Optional microphone standby service ready for a local hey_ankita.onnx model (independent of the floating orb)."}
                </p>
                {nativeStatus?.nativeBridgeAvailable &&
                  !nativeStatus.recordAudioGranted &&
                  !nativeStatus.wakeServiceRunning && (
                    <p className="mt-1 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Allow Microphone above before starting wake-word standby.
                    </p>
                  )}
                {nativeStatus?.nativeBridgeAvailable && nativeStatus.wakeLastError && (
                  <p className="mt-1 text-[11px] text-amber-700 dark:text-amber-300">
                    {nativeStatus.wakeLastError}
                  </p>
                )}
              </div>
            </div>
            {nativeStatus?.nativeBridgeAvailable && (
              <button
                type="button"
                disabled={
                  busyControl === "wake" ||
                  (!nativeStatus.recordAudioGranted && !nativeStatus.wakeServiceRunning)
                }
                onClick={() => void handleToggleWakeService()}
                className="inline-flex min-h-[34px] shrink-0 items-center rounded-lg bg-[#0F5C6E] px-3 text-xs font-semibold text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#22D3EE] dark:text-[#05070D] dark:hover:bg-[#67E8F9]"
              >
                {nativeStatus.wakeServiceRunning ? "Stop" : "Start"}
              </button>
            )}
          </div>

          {/* Battery Optimization */}
          <div className="flex flex-col gap-3 py-3.5 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex items-start gap-3">
              <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                <BatteryCharging className="h-4 w-4" />
              </div>
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Battery Optimization
                  </p>
                  <span
                    className={`inline-flex items-center rounded-md border px-2 py-0.5 text-[10px] font-medium ${
                      nativeStatus?.batteryOptimizationIgnored
                        ? statusBadgeClass("granted")
                        : statusBadgeClass("prompt")
                    }`}
                  >
                    {nativeStatus?.nativeBridgeAvailable
                      ? nativeStatus.batteryOptimizationIgnored
                        ? "Unrestricted"
                        : "Optimized"
                      : "Android APK only"}
                  </span>
                </div>
                <p className="mt-0.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Optional: allow unrestricted background use so the floating orb and voice standby aren&apos;t killed by Android Doze.
                </p>
              </div>
            </div>
            {nativeStatus?.nativeBridgeAvailable && (
              <button
                type="button"
                onClick={() => void openNativeBatteryOptimizationSettings()}
                className="inline-flex min-h-[34px] shrink-0 items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>Settings</span>
              </button>
            )}
          </div>
        </div>
      </section>

      <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
        <h3 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
          Other Required App Capabilities
        </h3>
        <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
          Additional capabilities declared for existing features. These are either granted automatically by Android or approved per session.
        </p>

        <div className="mt-3 divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
          <div className="flex items-center justify-between gap-4 py-3">
            <div className="flex items-start gap-3">
              <Volume2 className="mt-0.5 h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#22D3EE]" />
              <div>
                <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Audio Settings &amp; Routing
                </p>
                <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Used for voice playback and speaker routing during Talk Live.
                  <span className="ml-2 font-mono text-[10px] opacity-75">
                    MODIFY_AUDIO_SETTINGS
                  </span>
                </p>
              </div>
            </div>
            <span className="shrink-0 text-xs font-medium text-[#525C6E] dark:text-[#94A3B8]">
              {snapshot?.nativeBridgeAvailable ? "Allowed (Normal)" : "Managed by browser"}
            </span>
          </div>

          <div className="flex items-center justify-between gap-4 py-3">
            <div className="flex items-start gap-3">
              <Globe className="mt-0.5 h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#22D3EE]" />
              <div>
                <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Network &amp; Internet Access
                </p>
                <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Required for AI chat, web research, TTS, and provider API calls.
                  <span className="ml-2 font-mono text-[10px] opacity-75">
                    INTERNET
                  </span>
                </p>
              </div>
            </div>
            <span className="shrink-0 text-xs font-medium text-emerald-700 dark:text-emerald-300">
              Allowed
            </span>
          </div>

          <div className="flex items-center justify-between gap-4 py-3">
            <div className="flex items-start gap-3">
              <Monitor className="mt-0.5 h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#22D3EE]" />
              <div>
                <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Screen Capture
                </p>
                <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Requested each time you start screen sharing in Vision Lab (getDisplayMedia / MediaProjection).
                </p>
              </div>
            </div>
            <span className="shrink-0 text-xs font-medium text-[#525C6E] dark:text-[#94A3B8]">
              Per session
            </span>
          </div>
        </div>
      </section>
    </div>
  );
}
