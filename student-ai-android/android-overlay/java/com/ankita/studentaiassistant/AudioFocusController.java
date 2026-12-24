package com.ankita.studentaiassistant;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;

/**
 * Compliant Android AudioFocus, phone/VoIP call, and wired/Bluetooth headset observer.
 * Never crashes or leaves stuck audio focus when switching apps or taking calls.
 */
public final class AudioFocusController {

    public enum InterruptionKind {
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

    public interface InterruptionListener {
        void onInterruption(InterruptionKind kind);
    }

    private final Context appContext;
    private final AudioManager audioManager;
    private final InterruptionListener listener;
    private AudioFocusRequest focusRequest;
    private boolean registered = false;
    private volatile boolean hasFocus = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            hasFocus = false;
            listener.onInterruption(InterruptionKind.FOCUS_LOST);
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            hasFocus = false;
            if (isInCall()) {
                listener.onInterruption(InterruptionKind.CALL_STARTED);
            } else {
                listener.onInterruption(InterruptionKind.FOCUS_LOST_TRANSIENT);
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            listener.onInterruption(InterruptionKind.FOCUS_DUCK);
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            hasFocus = true;
            listener.onInterruption(InterruptionKind.FOCUS_GAINED);
        }
    };

    private final BroadcastReceiver deviceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            String action = intent.getAction();
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(action)) {
                listener.onInterruption(InterruptionKind.AUDIO_BECOMING_NOISY);
            } else if (Intent.ACTION_HEADSET_PLUG.equals(action)) {
                int state = intent.getIntExtra("state", -1);
                if (state == 1) {
                    listener.onInterruption(InterruptionKind.HEADSET_CONNECTED);
                } else if (state == 0) {
                    listener.onInterruption(InterruptionKind.HEADSET_DISCONNECTED);
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                listener.onInterruption(InterruptionKind.HEADSET_CONNECTED);
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                listener.onInterruption(InterruptionKind.HEADSET_DISCONNECTED);
            }
        }
    };

    public AudioFocusController(Context context, InterruptionListener listener) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.listener = listener;
    }

    public boolean hasAudioFocus() {
        return hasFocus;
    }

    public boolean isInCall() {
        if (audioManager == null) {
            return false;
        }
        int mode = audioManager.getMode();
        return mode == AudioManager.MODE_IN_CALL
            || mode == AudioManager.MODE_IN_COMMUNICATION
            || mode == AudioManager.MODE_RINGTONE;
    }

    public boolean requestSessionFocus() {
        if (audioManager == null) {
            return false;
        }
        registerReceivers();
        boolean granted;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
            }
            granted = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } else {
            granted = requestLegacyFocus();
        }
        hasFocus = granted;
        return granted;
    }

    @SuppressWarnings("deprecation")
    private boolean requestLegacyFocus() {
        return audioManager.requestAudioFocus(
            focusListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    public void release() {
        unregisterReceivers();
        if (audioManager == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest != null) {
                try {
                    audioManager.abandonAudioFocusRequest(focusRequest);
                } catch (Exception ignored) {
                }
                focusRequest = null;
            }
        } else {
            abandonLegacyFocus();
        }
        hasFocus = false;
    }

    @SuppressWarnings("deprecation")
    private void abandonLegacyFocus() {
        try {
            audioManager.abandonAudioFocus(focusListener);
        } catch (Exception ignored) {
        }
    }

    private void registerReceivers() {
        if (registered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        filter.addAction(Intent.ACTION_HEADSET_PLUG);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(deviceReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appContext.registerReceiver(deviceReceiver, filter);
            }
            registered = true;
        } catch (Exception ignored) {
        }
    }

    private void unregisterReceivers() {
        if (!registered) {
            return;
        }
        try {
            appContext.unregisterReceiver(deviceReceiver);
        } catch (Exception ignored) {
        }
        registered = false;
    }
}
