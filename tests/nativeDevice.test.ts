import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  createWebFallbackDeviceStatus,
  executeNativeDeviceAction,
  getNativeDeviceStatus,
  getNativeDeviceTelemetry,
  isAndroidNativeDeviceAvailable,
  normalizeNativeActionResult,
  normalizeNativeDeviceStatus,
  normalizeNativeTelemetry,
  openNativeAccessibilitySettings,
  openNativeOverlaySettings,
  startNativeWakeWordService,
  stopNativeWakeWordService,
} from "../src/lib/nativeDevice.ts";

describe("nativeDevice adapter (web fallback & payload normalization)", () => {
  it("reports native bridge unavailable outside Android Capacitor", () => {
    assert.equal(isAndroidNativeDeviceAvailable(), false);
  });

  it("returns safe non-throwing web fallback status", async () => {
    const status = await getNativeDeviceStatus();
    assert.equal(status.platform, "web");
    assert.equal(status.nativeBridgeAvailable, false);
    assert.equal(status.accessibilityEnabled, false);
    assert.equal(status.overlayVisible, false);
    assert.equal(status.wakeServiceRunning, false);
  });

  it("refuses native actions cleanly on web without faking success", async () => {
    const res = await executeNativeDeviceAction({ action: "tap", x: 0.5, y: 0.5 });
    assert.equal(res.ok, false);
    assert.equal(res.errorCode, "NOT_NATIVE_ANDROID");
  });

  it("returns null telemetry and false settings openers on web", async () => {
    assert.equal(await getNativeDeviceTelemetry(), null);
    assert.equal(await openNativeAccessibilitySettings(), false);
    assert.equal(await openNativeOverlaySettings(), false);
    const startRes = await startNativeWakeWordService();
    assert.equal(startRes.ok, false);
    const stopRes = await stopNativeWakeWordService();
    assert.equal(stopRes.ok, false);
  });

  it("normalizes Android plugin status payload accurately", () => {
    const parsed = normalizeNativeDeviceStatus(
      {
        platform: "android",
        sdkInt: 35,
        accessibilityEnabled: true,
        activePackage: "  com.android.chrome  ",
        overlayPermissionGranted: true,
        overlayVisible: false,
        overlayExpanded: false,
        wakeServiceRunning: true,
        wakeEngineState: "STANDBY_AWAITING_MODEL",
        wakeModelInstalled: false,
        wakeStatusMessage: "Ready for offline model",
        muted: false,
        paused: true,
        recordAudioGranted: true,
        batteryOptimizationIgnored: false,
      },
      123456
    );
    assert.equal(parsed.platform, "android");
    assert.equal(parsed.nativeBridgeAvailable, true);
    assert.equal(parsed.sdkInt, 35);
    assert.equal(parsed.accessibilityEnabled, true);
    assert.equal(parsed.activePackage, "com.android.chrome");
    assert.equal(parsed.wakeServiceRunning, true);
    assert.equal(parsed.wakeEngineState, "STANDBY_AWAITING_MODEL");
    assert.equal(parsed.paused, true);
    assert.equal(parsed.recordAudioGranted, true);
    assert.equal(parsed.batteryOptimizationIgnored, false);
    assert.equal(parsed.checkedAt, 123456);
  });

  it("falls back safely when status payload is null or invalid", () => {
    const fallback = createWebFallbackDeviceStatus(42);
    assert.deepEqual(normalizeNativeDeviceStatus(null, 42), fallback);
    assert.deepEqual(normalizeNativeDeviceStatus(undefined, 42), fallback);
  });

  it("normalizes action results safely", () => {
    assert.deepEqual(normalizeNativeActionResult({ ok: true, errorCode: "NONE", message: "Clicked." }), {
      ok: true,
      errorCode: "NONE",
      message: "Clicked.",
    });
    assert.equal(normalizeNativeActionResult(null).ok, false);
    assert.equal(normalizeNativeActionResult(null).errorCode, "BRIDGE_UNAVAILABLE");
    assert.equal(normalizeNativeActionResult({ ok: false, errorCode: "SECURITY_BLOCKED" }).errorCode, "SECURITY_BLOCKED");
  });

  it("normalizes native telemetry and rejects non-ok payloads", () => {
    assert.equal(normalizeNativeTelemetry(null), null);
    assert.equal(normalizeNativeTelemetry({ ok: false }), null);
    const t = normalizeNativeTelemetry({
      ok: true,
      model: "Pixel 8",
      androidVersion: "15",
      batteryPercent: 84,
      charging: true,
      temperatureC: 31.5,
      ramTotalGb: 8,
      ramUsedGb: 4.2,
      storageTotalGb: 128,
      storageFreeGb: 72.3,
      network: "Wi-Fi",
      activePackage: "com.ankita.studentaiassistant",
      screen: "1080x2400",
      flashlightOn: false,
    });
    assert.ok(t);
    assert.equal(t.source, "android_native");
    assert.equal(t.model, "Pixel 8");
    assert.equal(t.batteryPercent, 84);
    assert.equal(t.charging, true);
    assert.equal(t.network, "Wi-Fi");
  });
});
