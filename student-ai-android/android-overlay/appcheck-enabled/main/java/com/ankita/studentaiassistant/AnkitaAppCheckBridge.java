package com.ankita.studentaiassistant;

import android.content.Context;

import com.google.firebase.FirebaseApp;
import com.google.firebase.appcheck.FirebaseAppCheck;

/**
 * Enabled AnkitaAppCheckBridge compiled ONLY when a real google-services.json exists.
 * Delegates provider factory installation to variant-isolated AnkitaAppCheckProviderFactory
 * (Play Integrity strictly in release builds; debug provider strictly in debug builds).
 *
 * Security: Never logs App Check tokens or sensitive error details.
 */
final class AnkitaAppCheckBridge {

    interface TokenCallback {
        void onSuccess(String token, long expireTimeMillis);
        void onError(String message);
    }

    private static volatile boolean initialized = false;
    private static volatile boolean configured = false;

    private AnkitaAppCheckBridge() {}

    static synchronized void initialize(Context context) {
        if (initialized || context == null) {
            return;
        }
        initialized = true;
        try {
            if (FirebaseApp.getApps(context).isEmpty()) {
                FirebaseApp.initializeApp(context);
            }
            if (FirebaseApp.getApps(context).isEmpty()) {
                configured = false;
                return;
            }
            FirebaseAppCheck appCheck = FirebaseAppCheck.getInstance();
            AnkitaAppCheckProviderFactory.install(appCheck);
            appCheck.setTokenAutoRefreshEnabled(true);
            configured = true;
        } catch (Throwable ignored) {
            configured = false;
        }
    }

    static boolean isConfigured() {
        return configured;
    }

    static String getProviderName() {
        return configured ? AnkitaAppCheckProviderFactory.getProviderName() : "none";
    }

    static void getToken(Context context, boolean forceRefresh, TokenCallback callback) {
        initialize(context);
        if (!configured) {
            callback.onError("Firebase App Check could not be initialized.");
            return;
        }
        try {
            FirebaseAppCheck.getInstance()
                .getAppCheckToken(forceRefresh)
                .addOnSuccessListener(appCheckToken -> {
                    if (appCheckToken == null || appCheckToken.getToken() == null || appCheckToken.getToken().trim().isEmpty()) {
                        callback.onError("Firebase App Check returned an empty token.");
                        return;
                    }
                    callback.onSuccess(
                        appCheckToken.getToken(),
                        appCheckToken.getExpireTimeMillis()
                    );
                })
                .addOnFailureListener(ignored ->
                    callback.onError("Unable to obtain Firebase App Check token.")
                );
        } catch (Throwable ignored) {
            callback.onError("Unable to obtain Firebase App Check token.");
        }
    }
}
