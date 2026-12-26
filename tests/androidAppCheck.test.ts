import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import {
  getNativeAppCheckStatus,
  getNativeAppCheckToken,
  type NativeAppCheckPlugin,
} from "../src/lib/firebaseClient.ts";
import {
  clearClientAuthSession,
  mergeClientAuthHeaders,
  registerClientIdentityProvider,
} from "../src/lib/authClient.ts";

const PLUGIN_PATH =
  "student-ai-android/android-overlay/java/com/ankita/studentaiassistant/AnkitaAppCheckPlugin.java";
const MAIN_ACTIVITY_PATH =
  "student-ai-android/android-overlay/java/com/ankita/studentaiassistant/MainActivity.java";
const DISABLED_BRIDGE_PATH =
  "student-ai-android/android-overlay/appcheck-disabled/java/com/ankita/studentaiassistant/AnkitaAppCheckBridge.java";
const ENABLED_BRIDGE_PATH =
  "student-ai-android/android-overlay/appcheck-enabled/main/java/com/ankita/studentaiassistant/AnkitaAppCheckBridge.java";
const RELEASE_FACTORY_PATH =
  "student-ai-android/android-overlay/appcheck-enabled/release/java/com/ankita/studentaiassistant/AnkitaAppCheckProviderFactory.java";
const DEBUG_FACTORY_PATH =
  "student-ai-android/android-overlay/appcheck-enabled/debug/java/com/ankita/studentaiassistant/AnkitaAppCheckProviderFactory.java";
const GRADLE_HOOK_PATH = "student-ai-android/android-overlay/firebase-appcheck.gradle";
const APK_WORKFLOW_PATH = ".github/workflows/build-student-ai-apk.yml";

test("AnkitaAppCheckPlugin is implemented and registered in MainActivity without direct Firebase imports", () => {
  const pluginSrc = fs.readFileSync(PLUGIN_PATH, "utf8");
  assert.match(pluginSrc, /@CapacitorPlugin\(name = "AnkitaAppCheck"\)/);
  assert.match(pluginSrc, /public void isConfigured\(PluginCall call\)/);
  assert.match(pluginSrc, /public void getToken\(PluginCall call\)/);
  // Zero direct Firebase imports so builds without google-services.json compile cleanly
  assert.ok(!pluginSrc.includes("import com.google.firebase."));
  // Never logs tokens
  assert.ok(!/Log\.[dievw]\(/.test(pluginSrc));

  const mainSrc = fs.readFileSync(MAIN_ACTIVITY_PATH, "utf8");
  assert.match(mainSrc, /registerPlugin\(AnkitaAppCheckPlugin\.class\);/);
  // Existing plugins preserved
  assert.match(mainSrc, /registerPlugin\(AnkitaPermissionsPlugin\.class\);/);
  assert.match(mainSrc, /registerPlugin\(AnkitaDevicePlugin\.class\);/);
});

test("Debug and release App Check providers are strictly isolated and disabled bridge fails closed", () => {
  const disabledSrc = fs.readFileSync(DISABLED_BRIDGE_PATH, "utf8");
  assert.ok(!disabledSrc.includes("com.google.firebase"));
  assert.match(disabledSrc, /return false;/);
  assert.match(disabledSrc, /return "none";/);

  const enabledSrc = fs.readFileSync(ENABLED_BRIDGE_PATH, "utf8");
  assert.match(enabledSrc, /import com\.google\.firebase\.FirebaseApp;/);
  assert.match(enabledSrc, /import com\.google\.firebase\.appcheck\.FirebaseAppCheck;/);
  assert.match(enabledSrc, /AnkitaAppCheckProviderFactory\.install\(appCheck\);/);
  assert.match(enabledSrc, /setTokenAutoRefreshEnabled\(true\);/);
  assert.ok(!enabledSrc.includes("DebugAppCheckProviderFactory"));
  assert.ok(!/Log\.[dievw]\(/.test(enabledSrc));

  const releaseSrc = fs.readFileSync(RELEASE_FACTORY_PATH, "utf8");
  assert.match(releaseSrc, /PlayIntegrityAppCheckProviderFactory\.getInstance\(\)/);
  assert.match(releaseSrc, /return "play_integrity";/);
  assert.ok(!releaseSrc.includes("DebugAppCheckProviderFactory"));
  assert.ok(!releaseSrc.includes("appcheck.debug"));

  const debugSrc = fs.readFileSync(DEBUG_FACTORY_PATH, "utf8");
  assert.match(debugSrc, /DebugAppCheckProviderFactory\.getInstance\(\)/);
  assert.match(debugSrc, /return "debug";/);

  // No fake google-services.json committed
  assert.equal(fs.existsSync("student-ai-android/android/app/google-services.json"), false);
});

test("Gradle hook and GitHub Actions workflow enforce opt-in App Check, package check, and release isolation", () => {
  const gradle = fs.readFileSync(GRADLE_HOOK_PATH, "utf8");
  assert.match(gradle, /googleServicesFile\.exists\(\)/);
  assert.match(gradle, /com\.ankita\.studentaiassistant/);
  assert.match(gradle, /com\.google\.firebase:firebase-bom:33\.10\.0/);
  assert.match(gradle, /releaseImplementation "com\.google\.firebase:firebase-appcheck-playintegrity"/);
  assert.match(gradle, /debugImplementation "com\.google\.firebase:firebase-appcheck-debug"/);
  assert.match(gradle, /src\/ankitaAppCheckEnabled\/release\/java/);
  assert.match(gradle, /src\/ankitaAppCheckEnabled\/debug\/java/);
  assert.match(gradle, /src\/ankitaAppCheckDisabled\/java/);

  const workflow = fs.readFileSync(APK_WORKFLOW_PATH, "utf8");
  assert.match(workflow, /AnkitaAppCheckPlugin\.java/);
  assert.match(workflow, /firebase-appcheck\.gradle/);
  assert.match(workflow, /ankitaAppCheckDisabled/);
  assert.match(workflow, /ankitaAppCheckEnabled/);
  assert.match(workflow, /DebugAppCheckProviderFactory/);
  assert.match(workflow, /registerPlugin\(AnkitaAppCheckPlugin\.class\);/);
  assert.match(workflow, /com\.google\.gms:google-services:4\.4\.2/);
});

test("Native App Check JS bridge handles missing, unconfigured, failing, and configured plugins safely", async () => {
  // 1. Missing plugin
  assert.deepEqual(await getNativeAppCheckStatus(null), {
    configured: false,
    provider: "none",
  });
  assert.equal(await getNativeAppCheckToken(false, null), undefined);

  // 2. Unconfigured plugin (no google-services.json) must NOT call getToken
  let getTokenCalls = 0;
  const unconfiguredPlugin: NativeAppCheckPlugin = {
    async isConfigured() {
      return { configured: false, provider: "none" };
    },
    async getToken() {
      getTokenCalls += 1;
      return { token: "should-never-be-called" };
    },
  };
  assert.deepEqual(await getNativeAppCheckStatus(unconfiguredPlugin), {
    configured: false,
    provider: "none",
  });
  assert.equal(await getNativeAppCheckToken(false, unconfiguredPlugin), undefined);
  assert.equal(getTokenCalls, 0);

  // 3. Configured plugin returning real token + forceRefresh passthrough
  let lastForceRefresh: boolean | undefined;
  const configuredPlugin: NativeAppCheckPlugin = {
    async isConfigured() {
      return { configured: true, provider: "play_integrity" };
    },
    async getToken(opts) {
      lastForceRefresh = opts?.forceRefresh;
      return { token: "  real-appcheck-token-value  ", provider: "play_integrity" };
    },
  };
  assert.deepEqual(await getNativeAppCheckStatus(configuredPlugin), {
    configured: true,
    provider: "play_integrity",
  });
  assert.equal(await getNativeAppCheckToken(true, configuredPlugin), "real-appcheck-token-value");
  assert.equal(lastForceRefresh, true);

  // 4. Rejecting plugin returns undefined safely without throwing
  const failingPlugin: NativeAppCheckPlugin = {
    async isConfigured() {
      return { configured: true, provider: "play_integrity" };
    },
    async getToken() {
      throw new Error("Play Integrity unavailable");
    },
  };
  assert.equal(await getNativeAppCheckToken(false, failingPlugin), undefined);

  // 5. Token attaches strictly via X-Firebase-AppCheck header (never in URL)
  clearClientAuthSession();
  registerClientIdentityProvider(async () => ({
    firebaseIdToken: "hdr.payload.sig",
    appCheckToken: "appcheck-header-token",
  }));
  try {
    const merged = await mergeClientAuthHeaders({}, undefined);
    assert.equal(merged.get("X-Firebase-AppCheck"), "appcheck-header-token");
    assert.equal(merged.get("Authorization"), "Bearer hdr.payload.sig");
  } finally {
    registerClientIdentityProvider(null);
  }
});
