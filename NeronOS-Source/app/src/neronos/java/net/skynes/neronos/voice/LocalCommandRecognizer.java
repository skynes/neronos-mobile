package net.skynes.neronos.voice;

import android.content.Context;

import net.skynes.neronos.LocalCommand;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Confined to the same worker as the microphone. No Android or cloud recognizer fallback. */
public class LocalCommandRecognizer implements OfflineAsrBackend {
    private Model model;

    @Override
    public void prepare(Context app, BooleanSupplier active) throws IOException {
        if (model != null) return;
        Path path = ModelFiles.ensure(app.getNoBackupFilesDir().toPath(),
                () -> app.getAssets().open(ModelFiles.NAME + ".zip"), active);
        if (!active.getAsBoolean()) throw new CancellationException();
        LibVosk.vosk_set_log_level(-1);
        model = new Model(path.toString());
    }

    @Override
    public LocalCommand.Speech recognize(short[] pcm, BooleanSupplier active) throws IOException, JSONException {
        String grammar = new JSONArray(VoiceTurns.commandGrammar()).toString();
        String first = decode(pcm, 0, pcm.length, active, grammar);
        if (VoiceTurns.requestsPause(first) && !first.equals(decode(pcm, 0, pcm.length, active, null))) {
            return LocalCommand.verifySpeech("", null);
        }
        String second = LocalCommand.needsVerification(first) ? decode(pcm, 0, pcm.length, active, null) : null;
        return LocalCommand.verifySpeech(first, second);
    }

    @Override
    public String utterance(short[] pcm, SpeechWindow window, BooleanSupplier active, VoiceWorker.Mode mode)
            throws IOException, JSONException {
        if (!window.complete()) throw new IllegalArgumentException("Unfinished utterance");
        String grammar = mode == VoiceWorker.Mode.DICTATION ? null : new JSONArray(VoiceTurns.grammar()).toString();
        String text = decode(pcm, window.start(), window.end(), active, grammar);
        // A limited grammar alone can turn a similar name or a mention into an address.
        boolean verify = mode == VoiceWorker.Mode.ADDRESS && VoiceTurns.startsWithName(text)
                || mode == VoiceWorker.Mode.FOLLOW_UP && VoiceTurns.pauseCandidate(text);
        if (verify && !text.equals(decode(pcm, window.start(), window.end(), active, null))) return "";
        return text;
    }

    private String decode(short[] pcm, int start, int end, BooleanSupplier active, String grammar)
            throws IOException, JSONException {
        if (!active.getAsBoolean()) throw new CancellationException();
        StringBuilder result = new StringBuilder();
        short[] chunk = new short[CaptureMeter.RATE / 5];
        try (Recognizer decoder = grammar == null ? new Recognizer(model, CaptureMeter.RATE)
                : new Recognizer(model, CaptureMeter.RATE, grammar)) {
            for (int i = start; i < end; i += chunk.length) {
                if (!active.getAsBoolean()) throw new CancellationException();
                int count = Math.min(chunk.length, end - i);
                System.arraycopy(pcm, i, chunk, 0, count);
                if (decoder.acceptWaveForm(chunk, count)) append(result, decoder.getResult());
            }
            // Check the entire recording. Never dispatch partials or just the last phrase.
            if (!active.getAsBoolean()) throw new CancellationException();
            append(result, decoder.getFinalResult());
            if (!active.getAsBoolean()) throw new CancellationException();
            return result.toString();
        } finally {
            Arrays.fill(chunk, (short) 0);
        }
    }

    private static void append(StringBuilder text, String json) throws JSONException {
        String segment = new JSONObject(json).getString("text").trim();
        if (segment.isEmpty()) return;
        if (text.length() > 0) text.append(' ');
        text.append(segment);
    }

    @Override public void close() {
        if (model != null) {
            model.close();
            model = null;
        }
    }
}
