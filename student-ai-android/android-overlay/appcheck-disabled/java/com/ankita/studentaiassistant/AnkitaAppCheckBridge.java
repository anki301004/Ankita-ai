package com.ankita.studentaiassistant;

import android.content.Context;

/**
 * Fallback AnkitaAppCheckBridge compiled ONLY when google-services.json is absent.
 * Contains zero Firebase dependencies and never fabricates integrity tokens.
 */
final class AnkitaAppCheckBridge {

    interface TokenCallback {
        void onSuccess(String token, long expireTimeMillis);
        void onError(String message);
    }

    private AnkitaAppCheckBridge() {}

    static void initialize(Context context) {
        // No-op when Firebase Android configuration is absent.
    }

    static boolean isConfigured() {
        return false;
    }

    static String getProviderName() {
        return "none";
    }

    static void getToken(Context context, boolean forceRefresh, TokenCallback callback) {
        callback.onError("Firebase App Check is not configured (google-services.json missing).");
    }
}
