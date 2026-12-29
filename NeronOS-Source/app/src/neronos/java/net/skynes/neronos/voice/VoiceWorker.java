package net.skynes.neronos.voice;

import android.Manifest;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.RequiresPermission;

import com.f2p.neron.R;

import net.skynes.neronos.LocalCommand;

import org.json.JSONException;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Owns the recognizer, and serializes capture, recognition, playback and disposal. */
public final class VoiceWorker implements AutoCloseable {
    public enum Mode { DICTATION, ADDRESS, FOLLOW_UP }

    public interface Listener {
        void status(int message);
        void frame(int tenths, int level);
        void recorded(InputProbe.Clip clip);
        void recognized(LocalCommand.Speech speech, long decodingMs);
        void failed(int message);
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OfflineAsrBackend recognizer;
    private final InputProbe audio = new InputProbe();
    private volatile int generation;

    public VoiceWorker() {
        this(new TinyAsrBackend());
    }

    VoiceWorker(OfflineAsrBackend recognizer) {
        if (recognizer == null) throw new NullPointerException("recognizer");
        this.recognizer = recognizer;
    }

    private BooleanSupplier guard(BooleanSupplier valid) {
        int turn = generation;
        return () -> generation == turn && valid.getAsBoolean();
    }

    private void deliver(BooleanSupplier active, Runnable callback) {
        main.post(() -> { if (active.getAsBoolean()) callback.run(); });
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    public void utterance(Context app, AudioDeviceInfo usb, Mode mode, BooleanSupplier valid,
                          DialogVoice.Listener listener) {
        BooleanSupplier active = guard(valid);
        worker.execute(() -> {
            if (!active.getAsBoolean()) return;
            boolean inModel = mode != Mode.DICTATION;
            try {
                if (inModel) recognizer.prepare(app, active);
                inModel = false;
                deliver(active, () -> listener.status(R.string.local_connecting));
                SpeechWindow window = new SpeechWindow(mode == Mode.DICTATION);
                String text;
                try (InputProbe.Clip clip = audio.captureUntil(usb, SpeechWindow.LIMIT_SECONDS, active,
                        mode == Mode.DICTATION,
                        (pcm, end, level) -> {
                            if (end == CaptureMeter.FRAME) deliver(active, () -> listener.status(R.string.voice_wait));
                            boolean started = window.speaking();
                            boolean more = window.accept(level);
                            if (!started && window.speaking()) {
                                deliver(active, () -> listener.status(R.string.voice_hearing));
                            }
                            deliver(active, () -> listener.level(level));
                            return more;
                        })) {
                    boolean silent = false;
                    if (mode == Mode.DICTATION) {
                        int peak = 0;
                        for (int index = 0; index < window.end(); index++) {
                            peak = Math.max(peak, Math.abs((int) clip.pcm()[index]));
                        }
                        silent = peak == 0;
                        int gain = window.complete() ? CaptureMeter.amplify(clip.pcm(), window.start(), window.end()) : 1;
                        int amplitude = peak;
                        deliver(active, () -> listener.signal(amplitude, gain));
                    }
                    if (!window.complete()) {
                        int reason = silent ? R.string.local_silent : window.speaking() ? R.string.voice_clipped : R.string.voice_timeout;
                        deliver(active, () -> listener.failed(reason));
                        return;
                    }
                    inModel = true;
                    deliver(active, () -> listener.status(R.string.local_recognizing));
                    if (mode == Mode.DICTATION) {
                        recognizer.prepare(app, active);
                        deliver(active, listener::prepared);
                    }
                    text = recognizer.utterance(clip.pcm(), window, active, mode);
                }
                if (text.isBlank()) deliver(active, () -> listener.failed(mode == Mode.ADDRESS
                        ? R.string.voice_no_wake : R.string.voice_empty));
                else deliver(active, () -> listener.recognized(text));
            } catch (CancellationException ignored) {
                // The foreground owner has already stopped this turn.
            } catch (InputProbe.WrongRoute error) {
                deliver(active, () -> listener.failed(R.string.local_wrong_input));
            } catch (InputProbe.Silenced error) {
                deliver(active, () -> listener.failed(R.string.voice_muted));
            } catch (IOException | JSONException | LinkageError | RuntimeException error) {
                int message = inModel ? R.string.local_model_error : R.string.local_record_error;
                deliver(active, () -> listener.failed(message));
            }
        });
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    public void capture(Context app, AudioDeviceInfo usb, boolean diagnostic, BooleanSupplier valid,
                        Listener listener) {
        BooleanSupplier active = guard(valid);
        worker.execute(() -> {
            if (!active.getAsBoolean()) return;
            boolean inModel = !diagnostic;
            try {
                if (!diagnostic) recognizer.prepare(app, active);
                inModel = false;
                deliver(active, () -> listener.status(R.string.local_connecting));
                InputProbe.Clip clip = audio.record(usb, diagnostic, active,
                        (time, level) -> deliver(active, () -> listener.frame(time, level)));
                if (diagnostic) {
                    // Transfer ownership only if the activity still accepts this task.
                    main.post(() -> {
                        if (active.getAsBoolean()) listener.recorded(clip);
                        else clip.close();
                    });
                    return;
                }
                LocalCommand.Speech speech;
                long decodingMs;
                try (clip) {
                    if (!clip.hasSignal()) {
                        deliver(active, () -> listener.failed(R.string.local_silent));
                        return;
                    }
                    inModel = true;
                    deliver(active, () -> listener.status(R.string.local_recognizing));
                    long start = SystemClock.elapsedRealtime();
                    speech = recognizer.recognize(clip.pcm(), active);
                    decodingMs = SystemClock.elapsedRealtime() - start;
                }
                deliver(active, () -> listener.recognized(speech, decodingMs));
            } catch (CancellationException cancelled) {
                // The main thread has already invalidated the task and updated its journal.
            } catch (InputProbe.WrongRoute error) {
                deliver(active, () -> listener.failed(R.string.local_wrong_input));
            } catch (InputProbe.Silenced error) {
                deliver(active, () -> listener.failed(R.string.voice_muted));
            } catch (IOException | JSONException | LinkageError | RuntimeException error) {
                int message = inModel ? R.string.local_model_error : R.string.local_record_error;
                deliver(active, () -> listener.failed(message));
            }
        });
    }

    public void play(InputProbe.Clip clip, BooleanSupplier valid, Runnable done, Runnable failed) {
        BooleanSupplier active = guard(valid);
        worker.execute(() -> {
            try {
                audio.play(clip, active);
                deliver(active, done);
            } catch (CancellationException ignored) {
                // Stopped by the user or lifecycle.
            } catch (RuntimeException unavailable) {
                deliver(active, failed);
            }
        });
    }

    public void cancel() {
        generation++;
        audio.stop();
        worker.execute(recognizer::close);
    }

    @Override public void close() {
        cancel();
        worker.shutdown();
    }
}
