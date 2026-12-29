package net.skynes.neronos.voice;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.widget.SeekBar;
import android.widget.TextView;

import com.f2p.neron.R;

/** Per-user attenuation for local speech. Never raises a system stream or relaxes Android policy. */
public final class SpeechVolume {
    private SpeechVolume() {}

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("neron_voice", Context.MODE_PRIVATE);
    }

    public static int level(Context context) {
        return Math.max(0, Math.min(100, preferences(context).getInt("speech_gain", 100)));
    }

    static float gain(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        if (audio == null || notifications == null || ListeningState.paused(context)
                || audio.getMode() != AudioManager.MODE_NORMAL
                || audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL
                || notifications.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL
                || audio.isStreamMute(AudioManager.STREAM_MUSIC)) return 0;
        return level(context) / 100f;
    }

    public static void bind(Activity activity) {
        SeekBar slider = activity.findViewById(R.id.speech_gain);
        TextView label = activity.findViewById(R.id.speech_gain_label);
        slider.setProgress(level(activity));
        label.setText(activity.getString(R.string.control_gain, slider.getProgress()));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                label.setText(activity.getString(R.string.control_gain, value));
                if (fromUser) preferences(activity).edit().putInt("speech_gain", value).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
    }
}
