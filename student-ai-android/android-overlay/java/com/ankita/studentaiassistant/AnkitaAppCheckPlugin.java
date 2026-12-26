package com.ankita.studentaiassistant;

import android.content.Context;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Native Capacitor bridge for Firebase App Check.
 *
 * Delegates strictly to build-variant-isolated AnkitaAppCheckBridge so:
 * - Builds without google-services.json compile cleanly with zero Firebase deps
 *   and return configured=false (never fake integrity tokens).
 * - Release builds with google-services.json link ONLY Play Integrity.
 * - Debug builds with google-services.json link DebugAppCheckProviderFactory.
 *
 * Security: Never logs App Check tokens or exposes them in URLs.
 */
@CapacitorPlugin(name = "AnkitaAppCheck")
public class AnkitaAppCheckPlugin extends Plugin {

    @Override
    public void load() {
        super.load();
        Context ctx = getContext();
        if (ctx != null) {
            AnkitaAppCheckBridge.initialize(ctx.getApplicationContext());
        }
    }

    @PluginMethod
    public void isConfigured(PluginCall call) {
        Context ctx = getContext();
        if (ctx != null) {
            AnkitaAppCheckBridge.initialize(ctx.getApplicationContext());
        }
        JSObject result = new JSObject();
        result.put("configured", AnkitaAppCheckBridge.isConfigured());
        result.put("provider", AnkitaAppCheckBridge.getProviderName());
        call.resolve(result);
    }

    @PluginMethod
    public void getToken(PluginCall call) {
        Context ctx = getContext();
        if (ctx == null) {
            call.reject("Android context unavailable for App Check.", "APP_CHECK_UNAVAILABLE");
            return;
        }
        if (!AnkitaAppCheckBridge.isConfigured()) {
            call.reject(
                "Firebase App Check is not configured in this build.",
                "APP_CHECK_NOT_CONFIGURED"
            );
            return;
        }

        boolean forceRefresh = Boolean.TRUE.equals(call.getBoolean("forceRefresh", false));
        AnkitaAppCheckBridge.getToken(
            ctx.getApplicationContext(),
            forceRefresh,
            new AnkitaAppCheckBridge.TokenCallback() {
                @Override
                public void onSuccess(String token, long expireTimeMillis) {
                    if (token == null || token.trim().isEmpty()) {
                        call.reject("App Check returned an empty token.", "APP_CHECK_EMPTY_TOKEN");
                        return;
                    }
                    JSObject result = new JSObject();
                    result.put("token", token.trim());
                    result.put("expireTimeMillis", expireTimeMillis);
                    result.put("provider", AnkitaAppCheckBridge.getProviderName());
                    call.resolve(result);
                }

                @Override
                public void onError(String message) {
                    call.reject(
                        (message == null || message.trim().isEmpty())
                            ? "Unable to obtain Firebase App Check token."
                            : message,
                        "APP_CHECK_TOKEN_ERROR"
                    );
                }
            }
        );
    }
}
