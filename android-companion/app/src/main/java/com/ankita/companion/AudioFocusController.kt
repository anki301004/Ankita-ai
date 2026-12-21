package com.ankita.companion

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

enum class AudioInterruptionKind {
    CALL_STARTED,
    CALL_ENDED,
    FOCUS_LOST,
    FOCUS_LOST_TRANSIENT,
    FOCUS_DUCK,
    FOCUS_GAINED,
    AUDIO_BECOMING_NOISY,
    HEADSET_CONNECTED,
    HEADSET_DISCONNECTED
}

/**
 * Compliant Android AudioFocus, phone/VoIP call, and wired/Bluetooth headset observer.
 * Never crashes or leaves stuck audio focus when switching apps or taking calls.
 */
class AudioFocusController(
    context: Context,
    private val onInterruption: (AudioInterruptionKind) -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var registered = false
    private var hasFocus = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                onInterruption(AudioInterruptionKind.FOCUS_LOST)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
                if (mode == AudioManager.MODE_IN_CALL ||
                    mode == AudioManager.MODE_IN_COMMUNICATION ||
                    mode == AudioManager.MODE_RINGTONE
                ) {
                    onInterruption(AudioInterruptionKind.CALL_STARTED)
                } else {
                    onInterruption(AudioInterruptionKind.FOCUS_LOST_TRANSIENT)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                onInterruption(AudioInterruptionKind.FOCUS_DUCK)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                onInterruption(AudioInterruptionKind.FOCUS_GAINED)
            }
        }
    }

    private val deviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY ->
                    onInterruption(AudioInterruptionKind.AUDIO_BECOMING_NOISY)
                Intent.ACTION_HEADSET_PLUG -> {
                    val state = intent.getIntExtra("state", -1)
                    if (state == 1) onInterruption(AudioInterruptionKind.HEADSET_CONNECTED)
                    else if (state == 0) onInterruption(AudioInterruptionKind.HEADSET_DISCONNECTED)
                }
                BluetoothDevice.ACTION_ACL_CONNECTED ->
                    onInterruption(AudioInterruptionKind.HEADSET_CONNECTED)
                BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                    onInterruption(AudioInterruptionKind.HEADSET_DISCONNECTED)
            }
        }
    }

    fun isInCall(): Boolean {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    fun requestSessionFocus(): Boolean {
        val am = audioManager ?: return false
        registerReceivers()
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        hasFocus = granted
        return granted
    }

    fun release() {
        unregisterReceivers()
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let {
                try {
                    am.abandonAudioFocusRequest(it)
                } catch (_: Exception) {
                }
            }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            try {
                am.abandonAudioFocus(focusListener)
            } catch (_: Exception) {
            }
        }
        hasFocus = false
    }

    private fun registerReceivers() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(deviceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(deviceReceiver, filter)
            }
            registered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterReceivers() {
        if (!registered) return
        try {
            appContext.unregisterReceiver(deviceReceiver)
        } catch (_: Exception) {
        }
        registered = false
    }
}
