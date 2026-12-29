package net.skynes.neronos.voice;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;

import androidx.annotation.MainThread;

import com.f2p.neron.R;

import java.util.function.Consumer;

/** A single opt-out in Android's private storage for this user. Never persist an armed session. */
public final class ListeningState implements AutoCloseable {
    private static final String PAUSED = "paused";
    private final SharedPreferences preferences;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener;

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("neron_voice", Context.MODE_PRIVATE);
    }

    /** The owner keeps the listener alive until close. Main-thread writes notify all open screens. */
    public ListeningState(Context context, Consumer<Boolean> changed) {
        preferences = preferences(context);
        listener = (file, key) -> {
            if (PAUSED.equals(key)) changed.accept(file.getBoolean(PAUSED, false));
        };
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    public static boolean paused(Context context) {
        return preferences(context).getBoolean(PAUSED, false);
    }

    @MainThread public static void pause(Context context) {
        preferences(context).edit().putBoolean(PAUSED, true).apply();
    }

    /** A successful tap enables the controls. It never starts capture or replays a previous turn. */
    @MainThread public static int resumeFromTap(Activity activity) {
        if (!activity.hasWindowFocus() || activity.isFinishing() || activity.isDestroyed()) {
            return R.string.voice_paused;
        }
        int reason = inputProblem(activity);
        if (reason != 0) return reason;
        preferences(activity).edit().putBoolean(PAUSED, false).apply();
        return 0;
    }

    public static int inputProblem(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio.getMode() != AudioManager.MODE_NORMAL) return R.string.voice_call;
        // The built-in microphone is the default. USB is only an optional override.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return R.string.local_mic_denied;
        }
        return audio.isMicrophoneMute() ? R.string.voice_muted : 0;
    }

    @Override public void close() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
