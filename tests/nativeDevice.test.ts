import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  controlNativeVoiceOverlay,
  createWebFallbackDeviceStatus,
  executeNativeDeviceAction,
  getNativeDeviceStatus,
  getNativeDeviceTelemetry,
  getOverlayDisplayState,
  getWakeWordDisplayState,
  hideNativeVoiceOverlay,
  isAndroidNativeDeviceAvailable,
  normalizeNativeActionResult,
  normalizeNativeDeviceStatus,
  normalizeNativeTelemetry,
  openNativeAccessibilitySettings,
  openNativeOverlaySettings,
  showNativeVoiceOverlay,
  startNativeWakeWordService,
  stopNativeWakeWordService,
} from "../src/lib/nativeDevice.ts";

describe("nativeDevice adapter (Phase F independent overlay & wake-word)", () => {
  it("reports native bridge unavailable outside Android Capacitor", () => {
    assert.equal(isAndroidNativeDeviceAvailable(), false);
  });

  it("returns safe non-throwing web fallback status", async () => {
    const status = await getNativeDeviceStatus();
    assert.equal(status.platform, "web");
    assert.equal(status.nativeBridgeAvailable, false);
    assert.equal(status.accessibilityEnabled, false);
    assert.equal(status.overlayServiceRunning, false);
    assert.equal(status.overlayVisible, false);
    assert.equal(status.wakeServiceRunning, false);
    assert.equal(status.wakeModelInstalled, false);
    assert.equal(status.wakeDetectionOperational, false);
  });

  it("refuses native actions, overlay controls, and wake controls cleanly on web", async () => {
    const res = await executeNativeDeviceAction({ action: "tap", x: 0.5, y: 0.5 });
    assert.equal(res.ok, false);
    assert.equal(res.errorCode, "NOT_NATIVE_ANDROID");

    assert.equal((await showNativeVoiceOverlay()).ok, false);
    assert.equal((await hideNativeVoiceOverlay()).ok, false);
    assert.equal((await controlNativeVoiceOverlay("toggle_mute")).ok, false);
    assert.equal((await startNativeWakeWordService()).ok, false);
    assert.equal((await stopNativeWakeWordService()).ok, false);
  });

  it("returns null telemetry and false settings openers on web", async () => {
    assert.equal(await getNativeDeviceTelemetry(), null);
    assert.equal(await openNativeAccessibilitySettings(), false);
    assert.equal(await openNativeOverlaySettings(), false);
  });

  it("tracks overlay visible independently when microphone permission is denied and wake-word is stopped", () => {
    const parsed = normalizeNativeDeviceStatus({
      platform: "android",
      sdkInt: 35,
      overlayPermissionGranted: true,
      overlayServiceRunning: true,
      overlayVisible: true,
      overlayExpanded: false,
      overlayStatusMessage: "Visible",
      recordAudioGranted: false,
      wakeServiceRunning: false,
      wakeEngineState: "DISABLED",
      wakeModelInstalled: false,
      wakeDetectionOperational: false,
      wakeStatusMessage: "Stopped",
    });
    assert.equal(parsed.overlayServiceRunning, true);
    assert.equal(parsed.overlayVisible, true);
    assert.equal(parsed.recordAudioGranted, false);
    assert.equal(parsed.wakeServiceRunning, false);
    assert.equal(parsed.wakeDetectionOperational, false);
    assert.deepEqual(getOverlayDisplayState(parsed), { label: "Visible", active: true });
    assert.deepEqual(getWakeWordDisplayState(parsed), { label: "Mic permission needed", active: false });
  });

  it("never reports wakeDetectionOperational true when service is stopped or model is missing", () => {
    const runningNoModel = normalizeNativeDeviceStatus({
      platform: "android",
      sdkInt: 35,
      recordAudioGranted: true,
      wakeServiceRunning: true,
      wakeModelInstalled: false,
      wakeDetectionOperational: true, // spoofed/bad flag must be coerced false
    });
    assert.equal(runningNoModel.wakeDetectionOperational, false);
    assert.deepEqual(getWakeWordDisplayState(runningNoModel), { label: "Running · No Model", active: false });

    const stoppedWithModel = normalizeNativeDeviceStatus({
      platform: "android",
      sdkInt: 35,
      recordAudioGranted: true,
      wakeServiceRunning: false,
      wakeModelInstalled: true,
      wakeDetectionOperational: true, // spoofed/bad flag must be coerced false
    });
    assert.equal(stoppedWithModel.wakeDetectionOperational, false);
    assert.deepEqual(getWakeWordDisplayState(stoppedWithModel), { label: "Stopped (Model found)", active: false });

    const runningModelNoInference = normalizeNativeDeviceStatus({
      platform: "android",
      sdkInt: 35,
      recordAudioGranted: true,
      wakeServiceRunning: true,
      wakeModelInstalled: true,
      wakeDetectionOperational: false,
    });
    assert.equal(runningModelNoInference.wakeDetectionOperational, false);
    assert.deepEqual(getWakeWordDisplayState(runningModelNoInference), {
      label: "Running · Inference Pending",
      active: false,
    });
  });

  it("reports overlay hidden accurately even while wake-word service is running", () => {
    const parsed = normalizeNativeDeviceStatus({
      platform: "android",
      sdkInt: 34,
      overlayPermissionGranted: true,
      overlayServiceRunning: false,
      overlayVisible: false,
      overlayExpanded: true, // inconsistent flag must coerce false when not visible
      recordAudioGranted: true,
      wakeServiceRunning: true,
      wakeModelInstalled: false,
      wakeDetectionOperational: false,
    });
    assert.equal(parsed.overlayVisible, false);
    assert.equal(parsed.overlayExpanded, false);
    assert.equal(parsed.wakeServiceRunning, true);
    assert.deepEqual(getOverlayDisplayState(parsed), { label: "Permitted (Hidden)", active: false });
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
