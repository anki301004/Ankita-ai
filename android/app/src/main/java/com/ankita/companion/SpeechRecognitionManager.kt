package com.ankita.companion

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Explicit, user-triggered multi-language speech recognizer (Hindi, Hinglish, English).
 * IMPORTANT: This class is strictly for active command capture / push-to-talk —
 * it is NOT used as a fake always-on wake-word loop.
 */
class SpeechRecognitionManager(
    context: Context,
    private val onReady: () -> Unit,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String, Boolean) -> Unit,
    private val onRmsLevel: (Float) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startSingleCommand(languageTag: String = "en-IN", preferOffline: Boolean = false) {
        if (!PermissionManager.hasRecordAudio(appContext)) {
            onError("Microphone permission denied. Allow Microphone in App Settings.", true)
            return
        }
        if (!isAvailable()) {
            onError("Android Speech Recognition is unavailable on this device.", false)
            return
        }

        mainHandler.post {
            stopAndDestroy()
            try {
                val rec = SpeechRecognizer.createSpeechRecognizer(appContext)
                recognizer = rec
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = onReady()
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        onRmsLevel(normalized)
                    }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        onRmsLevel(0f)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (text.isNotEmpty()) onPartial(text)
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        stopAndDestroy()
                        if (text.isNotEmpty()) {
                            onResult(text)
                        } else {
                            onError("Didn't catch that. Tap Talk to try again.", false)
                        }
                    }

                    override fun onError(error: Int) {
                        val (msg, fatalPermission) = mapError(error)
                        stopAndDestroy()
                        onError(msg, fatalPermission)
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    if (preferOffline) {
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    }
                }
                rec.startListening(intent)
            } catch (e: Exception) {
                stopAndDestroy()
                onError("Could not start speech input: ${e.message ?: "error"}", false)
            }
        }
    }

    fun stopAndDestroy() {
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            try {
                rec.cancel()
                rec.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun mapError(code: Int): Pair<String, Boolean> = when (code) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Microphone permission denied." to true
        SpeechRecognizer.ERROR_NO_MATCH ->
            "No speech matched. Try speaking clearly." to false
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "No speech heard." to false
        SpeechRecognizer.ERROR_AUDIO ->
            "Audio recording error. Check if another app is using the mic." to false
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Speech recognition network unavailable (download offline Hindi/English pack in Android Settings)." to false
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Speech recognizer is busy. Wait a moment and retry." to false
        else -> "Speech error (code $code)." to false
    }
}
