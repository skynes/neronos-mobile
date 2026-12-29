package net.skynes.neronos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.f2p.neron.BuildConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;

final class PaddleReader {
    record Model(OrtEnvironment environment, OrtSession session, JSONArray alphabet, long nativeHandle) {}
    private static Model cached;
    private static ScheduledFuture<?> expiry;

    static void release() {
        PaddleDetector.release();
        if (expiry != null) expiry.cancel(false);
        expiry = null;
        var previous = cached;
        cached = null;
        if (previous != null) {
            try {
                if (previous.nativeHandle() != 0) NcnnOcr.close(previous.nativeHandle());
                else previous.session().close();
            }
            catch (OrtException | RuntimeException | LinkageError ignored) {}
        }
    }

    private static Model load(Context app, boolean preferNative) throws IOException, OrtException, JSONException {
        JSONArray alphabet;
        try (var dictionary = app.getAssets().open("paddle/alphabet.json")) {
            alphabet = new JSONArray(new String(dictionary.readAllBytes(), StandardCharsets.UTF_8));
        }
        if (preferNative && BuildConfig.NCNN_OCR) {
            try {
                long handle = NcnnOcr.open(app.getAssets());
                if (handle != 0) return new Model(null, null, alphabet, handle);
            } catch (RuntimeException | LinkageError unavailable) {}
        }
        try (var model = app.getAssets().open("paddle/rec.onnx");
             var options = new OrtSession.SessionOptions()) {
            var environment = OrtEnvironment.getEnvironment();
            options.setIntraOpNumThreads(3);
            return new Model(environment, environment.createSession(model.readAllBytes(), options), alphabet, 0);
        }
    }

    static ScreenOcr.Reading read(Context app, Bitmap crop, Rect area, boolean share, ScheduledExecutorService worker,
                                  ScreenOcr.History history)
            throws InterruptedException {
        var bands = PaddleLines.bands(crop);
        boolean page = crop.getWidth() >= 192 && crop.getHeight() >= 160 && (long) crop.getWidth() * crop.getHeight() <= 4000000
                && (crop.getHeight() > crop.getWidth() || bands.isEmpty() || bands.size() > 6);
        if (!page && (bands.isEmpty() || bands.size() > 10)) return null;
        if (expiry != null) expiry.cancel(false);
        try {
            if (cached == null) cached = load(app, true);
            if (page) {
                try {
                    var boxes = PaddleDetector.detect(app, crop);
                    if (!boxes.isEmpty()) {
                        try { return PaddlePage.read(app, cached, crop, area, boxes, share, history); }
                        catch (RuntimeException | LinkageError failed) {
                            if (cached.nativeHandle() == 0) throw failed;
                            release();
                            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                            cached = load(app, false);
                            history.rows = java.util.Map.of();
                            return PaddlePage.read(app, cached, crop, area, boxes, share, history);
                        }
                    }
                } catch (IOException | OrtException | LinkageError unavailable) {
                    PaddleDetector.release();
                    if (cached == null) return null;
                }
                if (bands.isEmpty() || bands.size() > 10) return null;
            }
            if (cached.nativeHandle() != 0) {
                try {
                    return recognize(cached, bands, crop, area, share, history);
                } catch (RuntimeException | LinkageError failed) {
                    release();
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    cached = load(app, false);
                }
            }
            history.rows = java.util.Map.of();
            history.reused = 0;
            return recognize(cached, bands, crop, area, share, history);
        } catch (IOException | JSONException | OrtException | RuntimeException | LinkageError unavailable) {
            release();
            return null;
        } finally {
            if (cached != null) expiry = worker.schedule(PaddleReader::release, 60, TimeUnit.SECONDS);
        }
    }

    private static ScreenOcr.Reading recognize(Model model, List<Rect> bands, Bitmap crop, Rect area, boolean share,
                                               ScreenOcr.History history)
            throws InterruptedException, OrtException {
        List<PaddleLines.Line> recognized;
        if (model.nativeHandle() != 0) {
            recognized = PaddleBatch.read(crop, bands, history, band -> {
                try { return PaddleLines.best(model, crop, band); }
                catch (OrtException failure) { throw new IllegalStateException(failure); }
            });
        } else {
            recognized = new ArrayList<>();
            for (var band : bands) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                recognized.add(PaddleLines.best(model, crop, band));
            }
        }
        var lines = new ArrayList<ScreenOcr.Line>();
        float minimum = 1;
        for (var line : recognized) {
            var band = line.area();
            minimum = Math.min(minimum, line.score());
            if (!line.text().isBlank()) lines.add(new ScreenOcr.Line(line.text(), area.left + band.centerX(), area.top + band.centerY()));
        }
        if (minimum < 0.30f || lines.stream().flatMapToInt(line -> line.text().codePoints())
                .filter(code -> Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN)
                .limit(2).count() < 2) return null;
        int confidence = Math.round(100 * minimum);
        boolean uncertain = confidence < 85 || ScreenOcr.uncertain(confidence, lines);
        return new ScreenOcr.Reading(lines, area, confidence, uncertain,
                share && uncertain ? PhotoOcr.preview(crop) : null,
                model.nativeHandle() != 0 ? "ppocrv5-ncnn-cpu" : "ppocrv5-mobile-cpu");
    }
}
