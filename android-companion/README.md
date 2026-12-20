# Ankita Gesture Companion (Android / Kotlin)

A standalone Kotlin + Jetpack Compose companion app implementing a custom `AccessibilityService` (`GestureAccessibilityService`) capable of performing programmatic tap, long press, swipe, scroll, and permitted global navigation actions (`Back`, `Home`, `Recents`).

## Project Structure

- `app/src/main/AndroidManifest.xml` — Declares `GestureAccessibilityService` with `android.permission.BIND_ACCESSIBILITY_SERVICE`, `AccessibilityService` intent filter, and metadata pointing to `accessibility_service_config.xml`.
- `app/src/main/res/xml/accessibility_service_config.xml` — Enables `android:canPerformGestures="true"` and `android:canRetrieveWindowContent="true"` with event filtering.
- `app/src/main/java/com/ankita/companion/GestureAccessibilityService.kt` — Implements:
  - `tap(x, y, durationMs)`, `longPress(x, y, durationMs)`, `tapNormalized(nx, ny)`, `longPressNormalized(nx, ny)`
  - `swipe(startX, startY, endX, endY, durationMs)` and `swipeNormalized(...)`
  - `scrollDown(durationMs)` and `scrollUp(durationMs)`
  - `clickNodeByText(label)` — taps visible buttons/labels via `findAccessibilityNodeInfosByText`
  - `typeText(text, submitSearch)` and `searchOnScreen(query)` — types into active/editable inputs with clipboard paste fallback and IME Enter submit (API 30+)
  - `performBack()`, `performHome()`, `performRecents()`
  - `openSettingsPanel(panel)` — opens Android Settings panels (`wifi`, `bluetooth`, `display`, `sound`, `battery`, `apps`, `notifications`, `location`, `accessibility`, `storage`)
  - `openAppByName(query)` — discovers and launches installed apps via `PackageManager` (`<queries>` configured for Android 11+)
  - `openUri(rawUrl)` — safely opens `http`, `https`, `mailto`, `tel`, and `sms` links via `ACTION_VIEW`
  - Native hardware & OS controls: `getDeviceTelemetry()` (`GET /device`: real battery %, °C, RAM, storage, network, active app), `setFlashlight`, `adjustDeviceVolume`, `openNotificationsShade`, `openQuickSettingsShade`, `takeDeviceScreenshot`, `lockDeviceScreen`, `setNativeAlarm`, and `setNativeTimer`
  - Safe `GestureDescription.StrokeDescription` clamping & `AccessibilityService.GestureResultCallback` handling on the main thread.
- `app/src/main/java/com/ankita/companion/CompanionBridgeClient.kt` — Zero-dependency HTTP polling client (`GET /api/bridge/poll`, `POST /api/bridge/ack`) that pairs with Ankita Talk Live using a 6-character code so spoken voice commands (including gestures, typing, searching, `open_settings`, `open_app`, and `open_url`) execute directly on the phone.
- `app/src/main/java/com/ankita/companion/AccessibilityStatusHelper.kt` — Checks `AccessibilityManager` + `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` and opens `Settings.ACTION_ACCESSIBILITY_SETTINGS`.
- `app/src/main/java/com/ankita/companion/MainActivity.kt` — Jetpack Compose Material 3 AMOLED test UI with live status indicator, Settings launcher, **Pair with Ankita Talk Live** card, quick **Write / Search / Tap Text** triggers, optional 2-second dispatch delay, coordinate tap/swipe forms, scroll verification rows, and live result logs.

## How to Build & Run

### Option A: Cloud APK (No PC / No Android Studio)
1. Push or upload this `android-companion/` folder to a GitHub repository.
2. Open the **Actions** tab — the included `.github/workflows/build-apk.yml` workflow builds `app-debug.apk` automatically.
3. Download **`ankita-gesture-companion-debug-apk`** from the workflow run, unzip, and install the APK on your Android phone.

### Option B: Android Studio (Local)
1. Open the `android-companion/` folder in **Android Studio** (Ladybug or newer recommended, JDK 17).
2. Let Gradle sync (compileSdk 35, targetSdk 35, minSdk 26).
3. Run the `app` configuration on a physical Android device or emulator (API 26+; gesture dispatch requires API 24+).
4. Tap **Enable in Accessibility Settings**, find **Ankita Gesture Control**, and toggle it **On**.
5. Return to the app — the status card automatically refreshes to **Service Enabled & Connected**.
6. In **Ankita Web → Talk Live**, copy the shown pair code (e.g. `ANK482`), paste the Ankita app URL and pair code inside **Pair with Ankita Talk Live**, and tap **Connect Live Voice Control**.
7. Turn on **Share Screen Live** in Talk Live and speak commands like *"scroll down"*, *"tap Search"*, *"write Bihar Board physics notes"*, *"go back"*, or *"go home"*.

## Android Security & Permission Caveats

- **Explicit user consent:** Apps can never silently enable their own `AccessibilityService`; users must toggle it manually in System Settings.
- **Android 13+ sideloaded APKs ("Restricted Settings"):** If the toggle is greyed out after installing via APK, go to **Settings → Apps → Ankita Gesture Companion → ⋮ (top right) → Allow restricted settings**, then return to Accessibility Settings.
- **Protected surfaces:** Gestures will not trigger or may return `onCancelled()` on lock screens, `FLAG_SECURE` windows (banking/password screens), runtime permission dialogs, or certain protected SystemUI bars.
- **Touch conflicts & overlays:** Active user touches or floating overlays (`SYSTEM_ALERT_WINDOW`) can cancel a dispatched gesture.
- **Battery optimization:** Some OEMs (Xiaomi/MIUI, Oppo, Vivo, Realme) aggressively stop background services; set battery usage to **Unrestricted** if the service disconnects unexpectedly.
- **Google Play policy:** Publishing an app using `AccessibilityService` on Google Play requires clear accessibility/user-approved automation justification and prominent in-app disclosure.
- **API note:** Android's SDK callback class is `AccessibilityService.GestureResultCallback` (this implementation handles both `onCompleted` and `onCancelled` safely on the main `Handler`).

## Troubleshooting

- **`Value <!doctype of type java.lang.String cannot be converted to JSONObject`:** AI Studio preview URLs (`ais-dev-*` and `ais-pre-*`) redirect non-browser HTTP clients to a cookie-check login HTML page. Use **Direct Phone Mode** (`http://127.0.0.1:8765`, enabled automatically whenever Ankita Gesture Control is connected!) by opening Ankita Web in Chrome on the **same phone**, or deploy Ankita to a public URL without login redirects.
- **`Enabled (waiting for system bind)`:** Common on Xiaomi / HyperOS / MIUI after installing or updating an APK. Open **Settings → Accessibility → Ankita Gesture Control**, toggle it **OFF and back ON**, and set **Battery saver → No restrictions** (plus **Autostart ON** on MIUI/HyperOS).

