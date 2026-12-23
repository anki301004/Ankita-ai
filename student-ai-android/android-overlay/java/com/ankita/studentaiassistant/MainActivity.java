package com.ankita.studentaiassistant;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;

import androidx.core.view.WindowInsetsControllerCompat;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(AnkitaPermissionsPlugin.class);
        super.onCreate(savedInstanceState);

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
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getBridge() != null && getBridge().getWebView() != null) {
            WebView webView = getBridge().getWebView();
            webView.post(() -> webView.evaluateJavascript(
                "window.dispatchEvent(new Event('ankita-permissions-refresh'));",
                null
            ));
        }
    }
}
