package com.ankita.companion

import android.content.Context
import android.content.SharedPreferences

enum class VoiceRecognitionLanguage(
    val prefKey: String,
    val bcp47Tag: String,
    val displayLabel: String
) {
    AUTO("auto", "en-IN", "Auto (Hindi / English)"),
    ENGLISH_IN("en-IN", "en-IN", "English (India)"),
    HINDI_IN("hi-IN", "hi-IN", "Hindi (हिन्दी)");

    companion object {
        fun fromPrefKey(raw: String?): VoiceRecognitionLanguage =
            entries.firstOrNull { it.prefKey.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class VoiceTtsMode(
    val prefKey: String,
    val displayLabel: String
) {
    CLOUD_WITH_LOCAL_FALLBACK("cloud_fallback", "Cloud + Local Fallback"),
    LOCAL_ONLY("local_only", "On-Device Only");

    companion object {
        fun fromPrefKey(raw: String?): VoiceTtsMode =
            entries.firstOrNull { it.prefKey.equals(raw?.trim(), ignoreCase = true) }
                ?: CLOUD_WITH_LOCAL_FALLBACK
    }
}

enum class VoiceBargeInMode(
    val prefKey: String,
    val displayLabel: String
) {
    BUTTON_AND_HEADSET("button_headset", "Button & Headset"),
    BUTTON_ONLY("button_only", "Button Only"),
    HANDS_FREE_AEC("hands_free_aec", "Hands-Free (AEC)");

    companion object {
        fun fromPrefKey(raw: String?): VoiceBargeInMode =
            entries.firstOrNull { it.prefKey.equals(raw?.trim(), ignoreCase = true) }
                ?: BUTTON_AND_HEADSET
    }
}

data class VoiceSettings(
    val recognitionLanguage: VoiceRecognitionLanguage = VoiceRecognitionLanguage.AUTO,
    val ttsMode: VoiceTtsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK,
    val voiceName: String = VoicePreferencesStore.DEFAULT_VOICE_NAME,
    val speechRate: Float = VoicePreferencesStore.DEFAULT_SPEECH_RATE,
    val pitch: Float = VoicePreferencesStore.DEFAULT_PITCH,
    val bargeInMode: VoiceBargeInMode = VoiceBargeInMode.BUTTON_AND_HEADSET,
    val idleTimeoutMs: Long = VoicePreferencesStore.DEFAULT_IDLE_TIMEOUT_MS
)

/**
 * Pure-JVM persistence logic for NON-SENSITIVE voice preferences.
 * Kept strictly separate from [SecureDeviceStore] — NEVER stores pairing codes, URLs, tokens, or transcripts.
 */
object VoicePreferencesStore {
    const val PREFS_NAME = "ankita_voice_preferences"

    const val KEY_RECOGNITION_LANG = "voice_recognition_lang"
    const val KEY_TTS_MODE = "voice_tts_mode"
    const val KEY_VOICE_NAME = "voice_name"
    const val KEY_SPEECH_RATE = "voice_speech_rate"
    const val KEY_PITCH = "voice_pitch"
    const val KEY_BARGE_IN_MODE = "voice_barge_in_mode"
    const val KEY_IDLE_TIMEOUT_MS = "voice_idle_timeout_ms"

    const val DEFAULT_VOICE_NAME = "Kore"
    const val DEFAULT_SPEECH_RATE = 1.0f
    const val MIN_SPEECH_RATE = 0.6f
    const val MAX_SPEECH_RATE = 1.8f

    const val DEFAULT_PITCH = 1.0f
    const val MIN_PITCH = 0.6f
    const val MAX_PITCH = 1.6f

    const val DEFAULT_IDLE_TIMEOUT_MS = 60_000L
    const val MIN_IDLE_TIMEOUT_MS = 15_000L
    const val MAX_IDLE_TIMEOUT_MS = 600_000L

    private val SAFE_VOICE_ID_REGEX = Regex("^[A-Za-z0-9_-]{2,40}$")

    fun sanitizeVoiceName(raw: String?): String {
        val clean = raw.orEmpty().trim()
        return if (SAFE_VOICE_ID_REGEX.matches(clean)) clean else DEFAULT_VOICE_NAME
    }

    fun clampSpeechRate(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE) else DEFAULT_SPEECH_RATE

    fun clampPitch(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(MIN_PITCH, MAX_PITCH) else DEFAULT_PITCH

    fun clampIdleTimeoutMs(raw: Long): Long =
        raw.coerceIn(MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS)

    fun resolveEffectiveLanguageTag(
        setting: VoiceRecognitionLanguage,
        lastDetectedTag: String? = null
    ): String {
        if (setting != VoiceRecognitionLanguage.AUTO) {
            return setting.bcp47Tag
        }
        val detected = lastDetectedTag.orEmpty().trim()
        return when {
            detected.startsWith("hi", ignoreCase = true) -> "hi-IN"
            detected.startsWith("en", ignoreCase = true) -> "en-IN"
            else -> setting.bcp47Tag
        }
    }

    fun load(store: CompanionKeyValueStore): VoiceSettings {
        val lang = VoiceRecognitionLanguage.fromPrefKey(store.getString(KEY_RECOGNITION_LANG))
        val ttsMode = VoiceTtsMode.fromPrefKey(store.getString(KEY_TTS_MODE))
        val voice = sanitizeVoiceName(store.getString(KEY_VOICE_NAME))
        val rate = clampSpeechRate(store.getString(KEY_SPEECH_RATE)?.toFloatOrNull() ?: DEFAULT_SPEECH_RATE)
        val pitch = clampPitch(store.getString(KEY_PITCH)?.toFloatOrNull() ?: DEFAULT_PITCH)
        val bargeIn = VoiceBargeInMode.fromPrefKey(store.getString(KEY_BARGE_IN_MODE))
        val idleMs = clampIdleTimeoutMs(store.getString(KEY_IDLE_TIMEOUT_MS)?.toLongOrNull() ?: DEFAULT_IDLE_TIMEOUT_MS)

        return VoiceSettings(
            recognitionLanguage = lang,
            ttsMode = ttsMode,
            voiceName = voice,
            speechRate = rate,
            pitch = pitch,
            bargeInMode = bargeIn,
            idleTimeoutMs = idleMs
        )
    }

    fun toPreferenceMap(settings: VoiceSettings): Map<String, String> = mapOf(
        KEY_RECOGNITION_LANG to settings.recognitionLanguage.prefKey,
        KEY_TTS_MODE to settings.ttsMode.prefKey,
        KEY_VOICE_NAME to sanitizeVoiceName(settings.voiceName),
        KEY_SPEECH_RATE to clampSpeechRate(settings.speechRate).toString(),
        KEY_PITCH to clampPitch(settings.pitch).toString(),
        KEY_BARGE_IN_MODE to settings.bargeInMode.prefKey,
        KEY_IDLE_TIMEOUT_MS to clampIdleTimeoutMs(settings.idleTimeoutMs).toString()
    )

    fun save(store: CompanionKeyValueStore, settings: VoiceSettings): Boolean {
        val entries = toPreferenceMap(settings)
        if (store is BatchCompanionKeyValueStore) {
            return store.putAllVerified(entries)
        }
        return entries.all { (k, v) -> store.putStringVerified(k, v) }
    }

    fun reset(store: CompanionKeyValueStore): Boolean = store.clearVerified()
}

/**
 * Optional batch-write extension implemented by [VoicePreferences] so all 7 settings
 * persist in a single synchronous `SharedPreferences.commit()` instead of 7 separate commits.
 */
internal interface BatchCompanionKeyValueStore : CompanionKeyValueStore {
    fun putAllVerified(entries: Map<String, String>): Boolean
}

/**
 * Android SharedPreferences wrapper for non-sensitive VoiceSettings.
 * Completely isolated from SecureDeviceStore ("ankita_companion_prefs" / "ankita_companion_secure_store").
 */
object VoicePreferences {
    fun load(context: Context): VoiceSettings {
        val prefs = context.applicationContext.getSharedPreferences(
            VoicePreferencesStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return VoicePreferencesStore.load(PrefsAdapter(prefs))
    }

    fun save(context: Context, settings: VoiceSettings): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(
            VoicePreferencesStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return VoicePreferencesStore.save(PrefsAdapter(prefs), settings)
    }

    fun reset(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(
            VoicePreferencesStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return VoicePreferencesStore.reset(PrefsAdapter(prefs))
    }

    private class PrefsAdapter(private val prefs: SharedPreferences) : BatchCompanionKeyValueStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) {
            putStringVerified(key, value)
        }
        override fun putStringVerified(key: String, value: String): Boolean {
            if (!prefs.edit().putString(key, value).commit()) return false
            return prefs.getString(key, null) == value
        }
        override fun putAllVerified(entries: Map<String, String>): Boolean {
            val editor = prefs.edit()
            entries.forEach { (k, v) -> editor.putString(k, v) }
            if (!editor.commit()) return false
            return entries.all { (k, v) -> prefs.getString(k, null) == v }
        }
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
