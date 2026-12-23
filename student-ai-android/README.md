# ANKITA Student AI Assistant — Standalone Capacitor Android Wrapper

This directory packages the **original root React/Vite Student AI web application** (`../dist`) into a standalone Android APK using **Capacitor 7.6.11**.

It is completely separate from the native Companion projects (`android/` and `android-companion/`). It does **not** package, launch, or display any Companion UI.

## Identity

| Field | Value |
|---|---|
| App name | `ANKITA Student AI Assistant` |
| Package ID (`appId`) | `com.ankita.studentaiassistant` |
| Web asset directory (`webDir`) | `../dist` |
| CI workflow | `.github/workflows/build-student-ai-apk.yml` |
| CI trigger | `workflow_dispatch` only (manual) |
| GitHub artifact name | `ankita-student-ai-debug-apk` |
| APK filename | `ankita-student-ai-debug.apk` |

## Toolchain Note (Java 21 vs. Java 17)

Capacitor **7.6.11** (`@capacitor/android@7.6.11`) hardcodes `JavaVersion.VERSION_21` in `capacitor/build.gradle` alongside AGP `8.7.2`, Gradle `8.11.1`, `compileSdkVersion = 35`, `targetSdkVersion = 35`, and `minSdkVersion = 23`.

Because compiling `@capacitor/android@7.6.11` with JDK 17 fails with `error: invalid source release: 21`, the CI workflow configures **JDK 21 (Temurin)** with **Android SDK API 35** and **Node 22** (required by both `@capacitor/cli@7.6.11` `>=20.0.0` and root `vite@8.3.0` `^20.19.0 || >=22.12.0`).

If JDK 17 is strictly required instead of JDK 21, the wrapper would need to be downgraded to Capacitor 6.x after explicit approval.

## Backend Limitation (Important)

**No production backend URL is configured yet.**

The root React/Vite app issues relative requests to backend routes including:

- `/api/chat` (AI chat)
- `/api/research/deep`, `/api/report/synthesize`, `/api/free/*` (research & synthesis)
- `/api/tts` and `/api/voices` (text-to-speech)
- `/api/transcribe` (audio transcription)
- `/api/live` (live voice agent)
- `/api/image/generate`, `/api/image/enhance`, `/api/vision/analyze`, `/api/flashcards/generate`, `/api/timetable/extract`
- `/api/providers/*` (provider management)

Inside a standalone Capacitor WebView served from `https://localhost`, relative `/api/*` requests have no Express server behind them. Therefore, **AI chat, research, TTS, transcription, live voice, and other backend-dependent features are NOT operational until a real HTTPS backend URL is deployed, configured, CORS-enabled for `https://localhost`, and verified end-to-end.**

Security rules:
- Do **not** invent a placeholder backend URL.
- Do **not** embed API keys or provider secrets in frontend code or this APK.

## Local Build Steps

The `android/` native project inside `student-ai-android/` is generated on demand and is not committed.

```bash
# 1. Build the original root React/Vite app into ../dist
npm --prefix .. install --no-audit --no-fund
npm --prefix .. run build

# 2. Install Capacitor 7.6.11 wrapper dependencies
npm install --no-audit --no-fund

# 3. Generate the Capacitor Android project and sync ../dist
npx cap add android
npx cap sync android

# 4. Assemble the debug APK (requires JDK 21 and Android SDK API 35)
cd android
./gradlew assembleDebug --no-daemon --stacktrace
```

Output debug APK:
`student-ai-android/android/app/build/outputs/apk/debug/app-debug.apk`

## CI Workflow

`.github/workflows/build-student-ai-apk.yml` runs **only on manual `workflow_dispatch`**. It:

1. Builds the root React/Vite app (`dist/`).
2. Installs Capacitor `7.6.11` wrapper dependencies in `student-ai-android/`.
3. Generates `student-ai-android/android/` with `npx cap add android` and syncs `../dist` with `npx cap sync android`.
4. Builds the debug APK with Gradle using JDK 21 and Android SDK API 35.
5. Copies it to `ankita-student-ai-debug.apk`.
6. Verifies archive integrity (`unzip -t`), package ID & app label (`aapt2 dump badging`), debug signature (`apksigner verify`), size, and SHA-256 checksum.
7. Uploads `ankita-student-ai-debug-apk` and `ankita-student-ai-debug-apk-sha256` artifacts.

This wrapper never modifies `android/`, `android-companion/`, `.github/workflows/build-apk.yml`, `.github/workflows/build-android-option-b.yml`, or any Companion APK routes.
