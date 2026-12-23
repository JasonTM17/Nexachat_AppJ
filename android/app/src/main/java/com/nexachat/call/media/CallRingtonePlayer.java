package com.nexachat.call.media;

import android.content.Context;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** Plays the user's default ringtone and a repeating vibration while an incoming call rings. */
public final class CallRingtonePlayer {
    private static final long[] VIBRATION_PATTERN = {0L, 700L, 500L, 700L, 1800L};
    private static final long RING_REPLAY_MS = 6000L;
    private final Context appContext;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable replayRingtone = this::playRingtone;
    private Ringtone ringtone;
    private Vibrator vibrator;
    private boolean ringing;

    public CallRingtonePlayer(Context context) {
        appContext = context.getApplicationContext();
    }

    public synchronized void start() {
        if (ringing) return;
        ringing = true;
        AudioManager audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager == null || audioManager.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return;

        try {
            Uri ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            ringtone = ringtoneUri == null ? null : RingtoneManager.getRingtone(appContext, ringtoneUri);
        } catch (RuntimeException ignored) {
            ringtone = null;
        }
        if (ringtone != null && audioManager.getRingerMode() == AudioManager.RINGER_MODE_NORMAL) {
            try {
                ringtone.setAudioAttributes(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.setLooping(true);
            } catch (RuntimeException ignored) {
                // Keep trying to play even if a vendor Ringtone rejects configuration.
            }
            playRingtone();
        }

        if (audioManager.getRingerMode() != AudioManager.RINGER_MODE_SILENT) {
            try {
                vibrator = getVibrator();
                if (vibrator != null && vibrator.hasVibrator()) {
                    vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, 0));
                }
            } catch (RuntimeException ignored) {
                vibrator = null;
            }
        }
    }

    public synchronized void stop() {
        ringing = false;
        handler.removeCallbacks(replayRingtone);
        if (ringtone != null) {
            try {
                ringtone.stop();
            } catch (RuntimeException ignored) {
                // The player is being discarded anyway.
            }
            ringtone = null;
        }
        if (vibrator != null) {
            try {
                vibrator.cancel();
            } catch (RuntimeException ignored) {
                // The vibrator service may be unavailable during teardown.
            }
            vibrator = null;
        }
    }

    private synchronized void playRingtone() {
        if (!ringing || ringtone == null) return;
        try {
            if (!ringtone.isPlaying()) ringtone.play();
        } catch (RuntimeException ignored) {
            // A transient audio-focus failure must not silence the whole ring window.
        }
        handler.removeCallbacks(replayRingtone);
        if (ringing) {
            // Watchdog: restarts a stopped ringtone on older APIs and recovers a looping
            // ringtone if the audio stack paused it.
            handler.postDelayed(replayRingtone, RING_REPLAY_MS);
        }
    }

    private Vibrator getVibrator() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager manager = (VibratorManager) appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return manager == null ? null : manager.getDefaultVibrator();
        }
        //noinspection deprecation
        return (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
    }
}
