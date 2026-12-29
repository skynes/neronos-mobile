package net.skynes.neronos;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Function;

final class PaddleBatch {
    private static final java.util.concurrent.ExecutorService HELPER = Executors.newSingleThreadExecutor();

    private static String key(Bitmap image, Rect band) {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        int width = band.width();
        int[] pixels = new int[width * Math.min(32, band.height())];
        var bytes = ByteBuffer.allocate(pixels.length * 4).order(ByteOrder.nativeOrder());
        var words = bytes.asIntBuffer();
        for (int top = band.top; top < band.bottom; top += 32) {
            int rows = Math.min(32, band.bottom - top);
            image.getPixels(pixels, 0, width, band.left, top, width, rows);
            words.clear();
            words.put(pixels, 0, width * rows);
            digest.update(bytes.array(), 0, width * rows * 4);
        }
        return width + ":" + band.height() + ":" + Base64.getEncoder().encodeToString(digest.digest());
    }

    static List<PaddleLines.Line> read(Bitmap image, List<Rect> bands, ScreenOcr.History history,
                                       Function<Rect, PaddleLines.Line> recognize) throws InterruptedException {
        return read(bands, history, band -> key(image, band), recognize);
    }

    static List<PaddleLines.Line> prepared(List<Rect> bands, Map<Rect, Bitmap> rows, ScreenOcr.History history,
                                          Function<Rect, PaddleLines.Line> recognize) throws InterruptedException {
        return read(bands, history, band -> "det:" + key(rows.get(band), new Rect(0, 0, band.width(), band.height())), recognize);
    }

    private static List<PaddleLines.Line> read(List<Rect> bands, ScreenOcr.History history, Function<Rect, String> fingerprint,
                                               Function<Rect, PaddleLines.Line> recognize) throws InterruptedException {
        var keys = new ArrayList<String>();
        var results = new ArrayList<PaddleLines.Line>();
        var missing = new ArrayList<Integer>();
        for (var band : bands) {
            var key = fingerprint.apply(band);
            keys.add(key);
            var previous = history.rows.get(key);
            if (previous == null) missing.add(results.size());
            results.add(previous == null ? null : new PaddleLines.Line(band, previous.text(), previous.score()));
        }
        for (int index = 0; index < missing.size(); index += 2) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int first = missing.get(index);
            if (index + 1 == missing.size()) {
                results.set(first, recognize.apply(bands.get(first)));
                break;
            }
            int second = missing.get(index + 1);
            var pending = CompletableFuture.supplyAsync(() -> recognize.apply(bands.get(second)), HELPER);
            try { results.set(first, recognize.apply(bands.get(first))); }
            finally { results.set(second, pending.join()); }
        }
        var next = new HashMap<String, ScreenOcr.History.Row>();
        for (int index = 0; index < results.size(); index++) {
            var line = results.get(index);
            next.put(keys.get(index), new ScreenOcr.History.Row(line.text(), line.score()));
        }
        history.rows = next;
        history.reused = bands.size() - missing.size();
        return results;
    }
}
