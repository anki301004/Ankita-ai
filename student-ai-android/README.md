
# ANKITA Student AI Assistant — Standalone Android APK

This folder contains a standalone Capacitor Android wrapper for the original ANKITA Student AI Assistant React/Vite web application.

## Project identity

- App name: ANKITA Student AI Assistant
- Android application ID: `com.ankita.studentaiassistant`
- Capacitor version: `7.6.11`
- Web application: Original React/Vite application in the repository root
- Android wrapper: `student-ai-android/`

This is a separate Android packaging project. It must not use or package the ANKITA Companion application or its Android source code.

## Requirements

- Node.js 22
- Java JDK 21
- Android SDK
- Android SDK Platform 35
- Android SDK Build Tools 35.0.0

Capacitor Android 7.6.11 requires Java 21. Java 17 may cause compilation errors such as `invalid source release: 21`.

## Build the web application

Run these commands from the repository root:

```bash
npm install
npm run build
```

The Vite build must generate the `dist/` directory.

## Install Android wrapper dependencies

```bash
cd student-ai-android
npm install
```

## Add and synchronize Android

If the Android platform has not been added yet:

```bash
npx cap add android
```

Synchronize the web application:

```bash
npx cap sync android
```

## Build the debug APK

```bash
cd android
./gradlew assembleDebug
```

The expected APK location is:

```text
student-ai-android/android/app/build/outputs/apk/debug/app-debug.apk
```

## GitHub Actions build

The standalone APK workflow is:

```text
.github/workflows/build-student-ai-apk.yml
```

It is configured for manual execution using `workflow_dispatch`.

To build:

1. Open the repository's Actions tab.
2. Select **Build ANKITA Student AI Standalone APK**.
3. Select the branch `feature/student-ai-standalone-apk`.
4. Click **Run workflow**.
5. Wait for the workflow to complete successfully.
6. Download the `ankita-student-ai-debug-apk` artifact.

The workflow should verify the application ID, app label, APK signature and SHA-256 checksum before uploading the APK artifact.

## Backend configuration and limitations

This Android wrapper packages the original frontend. It does not automatically deploy or provide a backend server.

Features that require backend APIs will work only after a real HTTPS backend has been deployed and configured.

Before release:

- Configure the actual backend URL in the application's supported configuration.
- Ensure the backend allows requests from the Capacitor Android origin, including `https://localhost`.
- Verify API connectivity and authentication from the installed APK.
- Never commit API keys, passwords, admin passcodes or other secrets into this repository.
- Do not use a placeholder backend URL as a production endpoint.

Without a configured backend, backend-dependent AI, search, provider failover and other server-powered features may not work.

## Project separation and safety

- Keep this wrapper separate from the ANKITA Companion Android application.
- Do not copy Companion UI, source code, package IDs or build outputs into this project.
- Do not modify unrelated application files as part of this wrapper setup.
- Do not replace the production Android workflow.
- Keep all standalone wrapper changes on `feature/student-ai-standalone-apk` until they are reviewed.

## Expected application identity

```text
App name: ANKITA Student AI Assistant
Application ID: com.ankita.studentaiassistant
```
