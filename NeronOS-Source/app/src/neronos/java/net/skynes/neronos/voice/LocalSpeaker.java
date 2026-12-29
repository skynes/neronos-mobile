package net.skynes.neronos.voice;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.Comparator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Speak the foreground screen's reply through an installed, offline-capable voice. */
public final class LocalSpeaker implements AutoCloseable {
    /** Main thread only. Events from stopped or superseded utterances are discarded. */
    public interface Playback {
        void started();
        void word(CharSequence text, int start, int end);
        void ended();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<Boolean> availability;
    private final Context app;
    private final ListeningState listening;
    private TextToSpeech engine;
    private boolean ready;
    private String utterance;
    private String spokenText;
    private Playback playback;
    private Consumer<Boolean> completion;
    private final Runnable timeout = () -> finish(utterance, false);

    public LocalSpeaker(Context context, Locale locale, Consumer<Boolean> availability) {
        this.availability = availability;
        app = context.getApplicationContext();
        listening = new ListeningState(app, paused -> {
            if (paused) stop();
        });
        try {
            engine = new TextToSpeech(app,
                    code -> main.post(() -> initialize(code, locale)));
        } catch (RuntimeException unavailable) {
            availability.accept(false);
        }
    }

    private void initialize(int status, Locale locale) {
        if (engine == null) return;
        try {
            Set<Voice> voices = status == TextToSpeech.SUCCESS ? engine.getVoices() : null;
            Voice voice = voices == null ? null : voices.stream()
                    .filter(v -> v.getLocale().getLanguage().equals(locale.getLanguage()))
                    .filter(v -> !v.isNetworkConnectionRequired())
                    .filter(v -> !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
                    .max(Comparator.comparingInt(Voice::getQuality)).orElse(null);
            ready = voice != null && engine.setVoice(voice) == TextToSpeech.SUCCESS;
            if (ready) {
                engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {
                        main.post(() -> {
                            if (playback != null && id != null && id.equals(utterance)) playback.started();
                        });
                    }
                    @Override public void onRangeStart(String id, int start, int end, int frame) {
                        main.post(() -> {
                            if (playback != null && id != null && id.equals(utterance)) {
                                playback.word(spokenText, start, end);
                            }
                        });
                    }
                    @Override public void onDone(String id) { main.post(() -> finish(id, true)); }
                    @Override public void onError(String id) {
                        main.post(() -> finish(id, false));
                    }
                    @Override public void onStop(String id, boolean interrupted) {
                        main.post(() -> finish(id, false));
                    }
                });
            }
        } catch (RuntimeException unavailable) {
            ready = false;
        }
        availability.accept(ready);
    }

    public boolean ready() { return ready; }
    public boolean speaking() { return utterance != null; }
    public void setPlaybackListener(Playback listener) { playback = listener; }

    public void say(String reply, Consumer<Boolean> result) {
        stop();
        float gain = SpeechVolume.gain(app);
        if (gain == 0) {
            result.accept(false);
            return;
        }
        if (!ready) {
            availability.accept(false);
            result.accept(false);
            return;
        }
        completion = result;
        utterance = UUID.randomUUID().toString();
        spokenText = reply;
        main.postDelayed(timeout, 15_000);
        try {
            Bundle options = new Bundle();
            options.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, gain);
            if (engine.speak(reply, TextToSpeech.QUEUE_FLUSH, options, utterance) != TextToSpeech.SUCCESS) {
                finish(utterance, false);
            }
        } catch (RuntimeException unavailable) {
            finish(utterance, false);
        }
    }

    private void finish(String id, boolean success) {
        if (id == null || !id.equals(utterance)) return;
        Consumer<Boolean> callback = completion;
        clearUtterance();
        if (!success) engine.stop();
        availability.accept(success);
        callback.accept(success);
    }

    private void clearUtterance() {
        main.removeCallbacks(timeout);
        if (utterance == null) return;
        completion = null;
        utterance = null;
        spokenText = null;
        if (playback != null) playback.ended();
    }

    public void stop() {
        clearUtterance();
        if (ready) engine.stop();
    }

    @Override public void close() {
        listening.close();
        stop();
        playback = null;
        ready = false;
        if (engine != null) engine.shutdown();
        engine = null;
    }
}
