package com.ankita.studentaiassistant;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

@CapacitorPlugin(
    name = "AnkitaPermissions",
    permissions = {
        @Permission(alias = "microphone", strings = { Manifest.permission.RECORD_AUDIO }),
        @Permission(alias = "camera", strings = { Manifest.permission.CAMERA }),
        @Permission(alias = "notifications", strings = { "android.permission.POST_NOTIFICATIONS" })
    }
)
public class AnkitaPermissionsPlugin extends Plugin {

    private static final String PREFS_NAME = "ankita_runtime_permissions_v1";
    private static final String KEY_REQUESTED_PREFIX = "requested_";

    private SharedPreferences getPrefs() {
        return getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private boolean wasEverRequested(String key) {
        return getPrefs().getBoolean(KEY_REQUESTED_PREFIX + key, false);
    }

    private void markRequested(String key) {
        getPrefs().edit().putBoolean(KEY_REQUESTED_PREFIX + key, true).apply();
    }

    private String resolveAndroidPermissionStatus(String key, String androidPermission) {
        Context context = getContext();
        Activity activity = getActivity();
        if (context == null) {
            return "unsupported";
        }
        int granted = ContextCompat.checkSelfPermission(context, androidPermission);
        if (granted == PackageManager.PERMISSION_GRANTED) {
            return "granted";
        }
        if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, androidPermission)) {
            return "denied";
        }
        if (wasEverRequested(key)) {
            return "permanently_denied";
        }
        return "prompt";
    }

    private String resolveNotificationsStatus() {
        Context context = getContext();
        if (context == null) {
            return "unsupported";
        }
        boolean enabled = NotificationManagerCompat.from(context).areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            String runtimeState = resolveAndroidPermissionStatus("notifications", "android.permission.POST_NOTIFICATIONS");
            if ("granted".equals(runtimeState) && !enabled) {
                return "permanently_denied";
            }
            return runtimeState;
        }
        return enabled ? "granted" : "permanently_denied";
    }

    private JSObject buildStatusPayload() {
        JSObject result = new JSObject();
        result.put("platform", "android");
        result.put("sdkInt", Build.VERSION.SDK_INT);
        result.put("microphone", resolveAndroidPermissionStatus("microphone", Manifest.permission.RECORD_AUDIO));
        result.put("camera", resolveAndroidPermissionStatus("camera", Manifest.permission.CAMERA));
        result.put("notifications", resolveNotificationsStatus());
        result.put("modifyAudioSettings", "granted");
        result.put("internet", "granted");
        return result;
    }

    @PluginMethod
    public void checkStatus(PluginCall call) {
        call.resolve(buildStatusPayload());
    }

    @PluginMethod
    public void requestPermission(PluginCall call) {
        String key = call.getString("permission", "");
        if ("microphone".equals(key)) {
            if ("granted".equals(resolveAndroidPermissionStatus("microphone", Manifest.permission.RECORD_AUDIO))) {
                call.resolve(buildStatusPayload());
                return;
            }
            markRequested("microphone");
            requestPermissionForAlias("microphone", call, "handlePermissionCallback");
            return;
        }
        if ("camera".equals(key)) {
            if ("granted".equals(resolveAndroidPermissionStatus("camera", Manifest.permission.CAMERA))) {
                call.resolve(buildStatusPayload());
                return;
            }
            markRequested("camera");
            requestPermissionForAlias("camera", call, "handlePermissionCallback");
            return;
        }
        if ("notifications".equals(key)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if ("granted".equals(resolveNotificationsStatus())) {
                    call.resolve(buildStatusPayload());
                    return;
                }
                markRequested("notifications");
                requestPermissionForAlias("notifications", call, "handlePermissionCallback");
                return;
            }
            // Pre-Android 13 notifications are controlled via app notification settings only.
            call.resolve(buildStatusPayload());
            return;
        }
        call.reject("Unsupported permission key: " + key);
    }

    @PermissionCallback
    private void handlePermissionCallback(PluginCall call) {
        call.resolve(buildStatusPayload());
    }

    @PluginMethod
    public void openAppSettings(PluginCall call) {
        try {
            Context context = getContext();
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            Uri uri = Uri.fromParts("package", context.getPackageName(), null);
            intent.setData(uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            JSObject result = new JSObject();
            result.put("opened", true);
            call.resolve(result);
        } catch (Exception ex) {
            call.reject("Could not open Android app settings: " + ex.getMessage());
        }
    }
}
