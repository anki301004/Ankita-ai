package com.ankita.studentaiassistant;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;

import androidx.core.view.WindowInsetsControllerCompat;

import com.getcapacitor.BridgeActivity;

import java.lang.ref.WeakReference;

public class MainActivity extends BridgeActivity {

    private static volatile WeakReference<MainActivity> instanceRef = null;

    public static void emitWebEvent(String eventName, String detailJson) {
        WeakReference<MainActivity> ref = instanceRef;
        MainActivity activity = ref != null ? ref.get() : null;
        if (activity == null || activity.getBridge() == null || activity.getBridge().getWebView() == null) {
            return;
        }
        WebView webView = activity.getBridge().getWebView();
        String safeJson = (detailJson == null || detailJson.trim().isEmpty()) ? "{}" : detailJson;
        String js = "window.dispatchEvent(new CustomEvent('" + eventName + "', { detail: " + safeJson + " }));";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(AnkitaPermissionsPlugin.class);
        registerPlugin(AnkitaDevicePlugin.class);
        registerPlugin(AnkitaAppCheckPlugin.class);
        super.onCreate(savedInstanceState);
        instanceRef = new WeakReference<>(this);

        Window window = getWindow();
        if (window != null) {
            int canvasColor = Color.parseColor("#05070D");
            int navBarColor = Color.parseColor("#0B101B");
            window.setStatusBarColor(canvasColor);
            window.setNavigationBarColor(navBarColor);
            View decorView = window.getDecorView();
            if (decorView != null) {
                WindowInsetsControllerCompat controller = new WindowInsetsControllerCompat(window, decorView);
                controller.setAppearanceLightStatusBars(false);
                controller.setAppearanceLightNavigationBars(false);
            }
        }

        handleWakeWordIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleWakeWordIntent(intent);
    }

    private void handleWakeWordIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(WakeWordService.EXTRA_WAKE_WORD_TRIGGER, false)) {
            return;
        }
        intent.removeExtra(WakeWordService.EXTRA_WAKE_WORD_TRIGGER);
        String source = intent.getStringExtra(WakeWordService.EXTRA_WAKE_SOURCE);
        String safeSource = (source == null || source.trim().isEmpty()) ? "wake_word" : source.replaceAll("[^a-zA-Z0-9_-]", "");
        if (getBridge() != null && getBridge().getWebView() != null) {
            WebView webView = getBridge().getWebView();
            webView.postDelayed(() -> webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('ankita-wake-word', { detail: { source: '" + safeSource + "' } }));",
                null
            ), 250L);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        instanceRef = new WeakReference<>(this);
        if (getBridge() != null && getBridge().getWebView() != null) {
            WebView webView = getBridge().getWebView();
            webView.post(() -> webView.evaluateJavascript(
                "window.dispatchEvent(new Event('ankita-permissions-refresh'));",
                null
            ));
        }
    }

    @Override
    public void onDestroy() {
        WeakReference<MainActivity> ref = instanceRef;
        if (ref != null && ref.get() == this) {
            instanceRef = null;
        }
        super.onDestroy();
    }
}
