package net.skynes.neronos.voice;

import android.content.Context;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

import net.skynes.neronos.LocalCommand;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

final class TinyAsrBackend implements OfflineAsrBackend {
    public interface Api extends Library {
        int tinyasr_version();
        Pointer tinyasr_load_file(String asr, String vad, byte[] error, long capacity);
        void tinyasr_set_threads(Pointer model, int threads);
        void tinyasr_free(Pointer model);
        Pointer tinyasr_file_new(Pointer model, String language, int beam, byte[] error, long capacity);
        void tinyasr_file_push(Pointer file, float[] pcm, long count);
        void tinyasr_file_finish(Pointer file);
        String tinyasr_file_next(Pointer file);
        void tinyasr_file_free(Pointer file);
    }

    private final OfflineAsrBackend fallback = new VoskAsrBackend();
    private Api api;
    private Pointer model;
    private String language;

    private static void check(BooleanSupplier active) {
        if (!active.getAsBoolean()) throw new CancellationException();
    }

    @Override public void prepare(Context app, BooleanSupplier active) throws IOException {
        check(active);
        String selected = VoiceLanguages.selected(app);
        if (selected.equals(language)) return;
        close();
        try {
            api = Native.load("tinyasr", Api.class, Map.of(Library.OPTION_STRING_ENCODING, "UTF-8"));
            if (api.tinyasr_version() != 10) throw new IOException("TinyASR ABI mismatch");
            Path asr = TinyFiles.ensure(app, TinyModel.forLanguage(selected), active);
            Path vad = TinyFiles.ensure(app, TinyModel.VAD, active);
            check(active);
            byte[] error = new byte[512];
            model = api.tinyasr_load_file(asr.toString(), vad.toString(), error, error.length);
            if (model == null) throw new IOException("Cannot load TinyASR model");
            api.tinyasr_set_threads(model, 2);
        } catch (IOException | LinkageError failure) {
            close();
            check(active);
            if (!"ru".equals(selected)) throw failure;
            fallback.prepare(app, active);
        }
        language = selected;
        check(active);
    }

    @Override public LocalCommand.Speech recognize(short[] pcm, BooleanSupplier active) throws IOException, JSONException {
        if (model == null) return fallback.recognize(pcm, active);
        String first = decode(pcm, 0, pcm.length, 4, active);
        String second = decode(pcm, 0, pcm.length, 1, active);
        return LocalCommand.verifySpeech(language, first, second);
    }

    @Override public String utterance(short[] pcm, SpeechWindow window, BooleanSupplier active, VoiceWorker.Mode mode)
            throws IOException, JSONException {
        if (model == null) return fallback.utterance(pcm, window, active, mode);
        if (!window.complete()) throw new IllegalArgumentException("Unfinished utterance");
        String result = decode(pcm, window.start(), window.end(), 4, active);
        if (mode != VoiceWorker.Mode.DICTATION && !result.equals(decode(pcm, window.start(), window.end(), 1, active))) {
            return "";
        }
        return result;
    }

    private String decode(short[] pcm, int start, int end, int beam, BooleanSupplier active) throws IOException, JSONException {
        check(active);
        byte[] error = new byte[512];
        Pointer file = api.tinyasr_file_new(model, language, beam, error, error.length);
        if (file == null) throw new IOException("Unsupported TinyASR model or language");
        float[] chunk = new float[CaptureMeter.RATE / 5];
        try {
            StringBuilder text = new StringBuilder();
            for (int offset = start; offset < end; offset += chunk.length) {
                check(active);
                int count = Math.min(end - offset, chunk.length);
                for (int index = 0; index < count; index++) chunk[index] = pcm[offset + index] / 32768f;
                api.tinyasr_file_push(file, chunk, count);
                drain(file, text, active);
            }
            check(active);
            api.tinyasr_file_finish(file);
            drain(file, text, active);
            check(active);
            return text.toString().trim();
        } finally {
            Arrays.fill(chunk, 0f);
            api.tinyasr_file_free(file);
        }
    }

    private void drain(Pointer file, StringBuilder text, BooleanSupplier active) throws JSONException {
        while (true) {
            check(active);
            String result = api.tinyasr_file_next(file);
            if (result == null) return;
            JSONArray words = new JSONArray(result);
            for (int index = 0; index < words.length(); index++) {
                JSONObject word = words.getJSONObject(index);
                if (text.length() > 0 && !word.optBoolean("join")) text.append(' ');
                text.append(word.getString("text"));
            }
        }
    }

    @Override public void close() {
        if (model != null) api.tinyasr_free(model);
        model = null;
        language = null;
        fallback.close();
    }
}
