package com.ankita.companion

import android.content.Context
import android.content.SharedPreferences

/**
 * Pure-JVM preference store for optional remote browser-to-tablet bridge mode.
 *
 * Disabled (`false`) by default in the unified ANKITA AI app so neither
 * [LocalBridgeServer] nor [CompanionBridgeClient] runs during normal startup.
 */
object RemoteBridgePreferenceStore {
    const val PREFS_NAME = "ankita_remote_bridge_prefs"
    const val KEY_ENABLED = "remote_bridge_enabled"

    fun isEnabled(store: CompanionKeyValueStore): Boolean =
        store.getString(KEY_ENABLED)?.equals("true", ignoreCase = true) == true

    fun setEnabled(store: CompanionKeyValueStore, enabled: Boolean): Boolean =
        store.putStringVerified(KEY_ENABLED, enabled.toString())
}

/**
 * Android wrapper for optional, disabled-by-default remote browser-to-tablet bridge control.
 * Lives in `:companion` so [GestureAccessibilityService] never depends on `:app`.
 */
object RemoteBridgeSettings {
    fun isEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(
            RemoteBridgePreferenceStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return RemoteBridgePreferenceStore.isEnabled(SimpleKvAdapter(prefs))
    }

    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(
            RemoteBridgePreferenceStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val saved = RemoteBridgePreferenceStore.setEnabled(SimpleKvAdapter(prefs), enabled)
        if (!saved) return false
        if (!enabled) {
            LocalBridgeServer.stop()
        } else if (!AutomationControlState.isExecutionBlocked()) {
            AccessibilityServiceRegistry.withActiveService { service, _ ->
                LocalBridgeServer.start(service)
                CompanionActionResult.Executed("Local bridge started.")
            }
        }
        return true
    }

    private class SimpleKvAdapter(private val prefs: SharedPreferences) : CompanionKeyValueStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) {
            putStringVerified(key, value)
        }
        override fun putStringVerified(key: String, value: String): Boolean =
            prefs.edit().putString(key, value).commit() && prefs.getString(key, null) == value
        override fun remove(key: String) {
            removeVerified(key)
        }
        override fun removeVerified(key: String): Boolean = prefs.edit().remove(key).commit()
        override fun clear() {
            clearVerified()
        }
        override fun clearVerified(): Boolean = prefs.edit().clear().commit()
    }
}
