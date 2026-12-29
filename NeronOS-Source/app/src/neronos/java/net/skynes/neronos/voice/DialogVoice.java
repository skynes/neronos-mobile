package net.skynes.neronos.voice;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import com.f2p.neron.R;
import net.skynes.neronos.CommandTiming;

/** One offline dictation. Monitor route changes through review and reply without holding the mic. */
public final class DialogVoice implements AutoCloseable {
    public interface Listener {
        void status(int messageRes);
        default void level(int level) {}
        default void prepared() {}
        default void signal(int peak, int gain) {}
        default void recognized(String text, CommandTiming timing) { recognized(text); }
        void recognized(String text);
        void failed(int messageRes);
    }

    private final Activity activity;
    private final Listener listener;
    private final AudioManager audio;
    private final VoiceWorker worker = new VoiceWorker();
    private final ListeningState listening;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> fail(R.string.voice_timeout);
    private final Runnable release = worker::cancel;
    private final AudioManager.OnModeChangedListener mode = value -> {
        if (value != AudioManager.MODE_NORMAL) fail(R.string.voice_call);
    };
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { checkRoute(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { checkRoute(); }
    };

    private volatile Object current;
    private CommandTiming timing;
    private int input;
    private boolean closed, watching, dictated;

    public DialogVoice(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        audio = activity.getSystemService(AudioManager.class);
        listening = new ListeningState(activity, paused -> {
            if (paused) stop();
        });
    }

    public boolean busy() { return current != null; }

    public void start() {
        if (closed || busy() || !activity.hasWindowFocus() || activity.isFinishing()) return;
        stop();
        int problem = ListeningState.paused(activity) ? R.string.voice_paused : ListeningState.inputProblem(activity);
        if (problem != 0) {
            listener.failed(problem);
            return;
        }
        AudioDeviceInfo input = InputProbe.firstSystem(audio);
        Object token = new Object();
        current = token;
        timing = new CommandTiming();
        timing.mark("mic language=" + VoiceLanguages.selected(activity));
        main.removeCallbacks(release);
        dictated = true;
        watch(input);
        main.postDelayed(timeout, 30_000);
        listener.status(R.string.local_preparing);
        if (current != token) return;
        capture(token, input, true);
    }

    private void capture(Object token, AudioDeviceInfo input, boolean allowRetry) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail(R.string.local_mic_denied);
            return;
        }
        worker.utterance(activity.getApplicationContext(), input, VoiceWorker.Mode.DICTATION,
                () -> current == token, new Listener() {
            @Override public void status(int message) {
                if (current != token) return;
                timing.mark(activity.getResources().getResourceEntryName(message));
                listener.status(message);
            }
            @Override public void prepared() { if (current == token) timing.mark("model_ready"); }
            @Override public void signal(int peak, int gain) {
                if (current == token) timing.mark("signal source=mic peak=" + peak + " gain=" + gain);
            }
            @Override public void level(int level) { if (current == token) listener.level(level); }
            @Override public void failed(int message) {
                if (current != token) return;
                if (allowRetry && message == R.string.voice_empty && activity.hasWindowFocus()
                        && !activity.isFinishing() && !ListeningState.paused(activity)) {
                    if (!checkRoute()) return;
                    timing.mark("retry reason=voice_empty");
                    capture(token, input, false);
                } else fail(message);
            }

            @Override public void recognized(String text) {
                if (current != token || !checkRoute()) return;
                timing.mark("recognized");
                current = null;
                main.removeCallbacks(timeout);
                main.postDelayed(release, 30_000);
                if (!activity.hasWindowFocus() || activity.isFinishing()) {
                    stop();
                    return;
                }
                if (VoiceTurns.requestsPause(text)) ListeningState.pause(activity);
                else listener.recognized(text, timing);
            }
        });
    }

    private void watch(AudioDeviceInfo usb) {
        input = usb == null ? -1 : usb.getId();
        watching = true;
        audio.addOnModeChangedListener(activity.getMainExecutor(), mode);
        audio.registerAudioDeviceCallback(devices, main);
    }

    /** A typed question can have an offline spoken reply without a microphone. */
    public void watchOutput() {
        if (!watching) watch(InputProbe.firstSystem(audio));
    }

    public boolean checkRoute() {
        if (!watching) return true;
        AudioDeviceInfo selected = input == -1 ? null : findInput(input);
        if (input != -1 && selected == null) fail(R.string.local_disconnected);
        else if (audio.getMode() != AudioManager.MODE_NORMAL) fail(R.string.voice_call);
        else if (dictated) {
            int reason = ListeningState.inputProblem(activity);
            if (reason != 0) fail(reason);
        }
        return watching;
    }

    private AudioDeviceInfo findInput(int id) {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.isSource() && device.getId() == id) return device;
        }
        return null;
    }

    private void fail(int message) {
        if (!watching) return;
        if (busy()) timing.mark("failed reason=" + activity.getResources().getResourceEntryName(message));
        stop();
        listener.failed(message);
    }

    private void finishCapture() {
        if (!busy()) return;
        timing.mark("stopped");
        current = null;
        main.removeCallbacks(timeout);
        worker.cancel();
    }

    public void stop() {
        finishCapture();
        if (!watching) return;
        watching = dictated = false;
        audio.unregisterAudioDeviceCallback(devices);
        audio.removeOnModeChangedListener(mode);
    }

    @Override public void close() {
        if (closed) return;
        listening.close();
        stop();
        closed = true;
        main.removeCallbacks(release);
        worker.close();
    }
}
