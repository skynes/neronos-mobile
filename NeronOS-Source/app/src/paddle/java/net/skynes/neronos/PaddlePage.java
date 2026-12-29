package net.skynes.neronos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import ai.onnxruntime.OrtException;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

final class PaddlePage {
    static ScreenOcr.Reading read(Context app, PaddleReader.Model model, Bitmap crop, Rect area,
                                  List<PaddleDetector.Box> boxes, boolean share, ScreenOcr.History history)
            throws InterruptedException {
        var images = new IdentityHashMap<Rect, Bitmap>();
        var bands = new ArrayList<Rect>();
        int pixels = 0;
        try {
            var layout = rows(boxes);
            for (var box : layout) {
                var band = box.area();
                pixels += band.width() * band.height();
                if (bands.size() >= 40 || pixels > 5000000) break;
                bands.add(band);
                images.put(band, PaddleDetector.straighten(crop, box));
            }
            if (bands.isEmpty()) return null;
            var lines = PaddleBatch.prepared(bands, images, history, band -> PaddleLines.printed(model, images.get(band), band));
            boolean repaired = repair(app, images, lines);
            var joined = completePrices(model, crop, join(lines));
            float minimum = (float) lines.stream().mapToDouble(PaddleLines.Line::score).min().orElse(0);
            var result = new ArrayList<ScreenOcr.Line>();
            int length = 0;
            for (var line : joined) {
                minimum = Math.min(minimum, line.score());
                length += line.text().length() + 1;
                if (length > 4000) break;
                result.add(new ScreenOcr.Line(line.text(), area.left + line.area().centerX(), area.top + line.area().centerY()));
            }
            int confidence = Math.round(100 * minimum);
            boolean uncertain = bands.size() != layout.size() || length > 4000 || confidence < 85 || ScreenOcr.uncertain(confidence, result)
                    || joined.stream().anyMatch(line -> line.text().matches(".*[0-9][.．][0-9]?"));
            String engine = model.nativeHandle() == 0 ? "ppocrv5-det-onnx" : "ppocrv5-det-ncnn";
            return new ScreenOcr.Reading(result, area, confidence, uncertain, share && uncertain ? PhotoOcr.preview(crop) : null,
                    repaired ? engine + "+tesseract" : engine);
        } finally { images.values().forEach(Bitmap::recycle); }
    }

    static List<PaddleDetector.Box> rows(List<PaddleDetector.Box> boxes) {
        var result = new ArrayList<PaddleDetector.Box>();
        for (int index = 0; index < boxes.size();) {
            var first = boxes.get(index++);
            var bounds = new Rect(first.area());
            int center = bounds.centerY(), height = bounds.height();
            while (index < boxes.size()) {
                var next = boxes.get(index).area();
                if (next.centerY() - center > .4 * Math.min(height, next.height())) break;
                bounds.union(next);
                height = Math.min(height, next.height());
                index++;
            }
            if (bounds.equals(first.area())) result.add(first);
            else {
                int half = Math.max(height / 2, bounds.height() / 3);
                bounds.top = Math.max(bounds.top, center - half);
                bounds.bottom = Math.min(bounds.bottom, center + half);
                result.add(new PaddleDetector.Box(bounds, 0));
            }
        }
        return result;
    }

    private static List<PaddleLines.Line> completePrices(PaddleReader.Model model, Bitmap crop, List<PaddleLines.Line> lines)
            throws InterruptedException {
        int attempts = 0;
        for (int index = 0; index < lines.size() && attempts < 4; index++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var line = lines.get(index);
            boolean decimal = line.text().matches(".*[0-9][.．][0-9]?");
            if (!decimal && !line.text().matches(".*[^0-9.．][0-9]{1,4}")) continue;
            var area = line.area();
            int next = index + 1 < lines.size() ? lines.get(index + 1).area().top : crop.getHeight();
            if (next - area.bottom < area.height() / 2 || area.width() < 3 * area.height()) continue;
            var tail = numericTail(crop, area, next);
            if (tail == null) continue;
            attempts++;
            var part = Bitmap.createBitmap(crop, tail.left, tail.top, tail.width(), tail.height());
            PaddleLines.Line digits;
            try { digits = PaddleLines.printed(model, part, tail); }
            finally { part.recycle(); }
            if (digits.score() < .9f || !digits.text().matches("[0-9]{1,2}")) continue;
            String prefix = line.text();
            if (!decimal) {
                if (digits.text().length() != 2) continue;
                try {
                    var check = PaddleLines.read(model, crop, area, 1.5f);
                    String amount = prefix.replaceFirst("^.*[^0-9]", "");
                    if (check.score() < .75f || !check.text().matches(".*[^0-9]" + amount + "[.．]")) continue;
                    prefix += check.text().substring(check.text().length() - 1);
                } catch (OrtException unavailable) { continue; }
            }
            String combined = prefix + digits.text();
            if (!combined.matches(".*[.．][0-9]{2}")) continue;
            var bounds = new Rect(area);
            bounds.union(tail);
            lines.set(index, new PaddleLines.Line(bounds, combined, Math.min(line.score(), digits.score())));
        }
        return lines;
    }

    static Rect numericTail(Bitmap crop, Rect area, int next) {
        int height = area.height(), left = area.left, top = area.bottom - height / 12;
        int bottom = Math.min(next + height / 8, Math.min(crop.getHeight(), top + height));
        if (height < 12 || bottom <= top) return null;
        int width = Math.min(area.width(), height * 2);
        int[] pixels = new int[width * (bottom - top)];
        crop.getPixels(pixels, 0, width, left, top, width, bottom - top);
        int[] levels = new int[pixels.length];
        for (int index = 0; index < pixels.length; index++) levels[index] = pixels[index] >> 8 & 255;
        java.util.Arrays.sort(levels);
        int limit = levels[levels.length * 3 / 4] * 2 / 3;
        var ink = new Rect();
        for (int col = 0; col < width; col++) {
            if (!ink.isEmpty() && left + col - ink.right >= height / 10) break;
            int count = 0, low = bottom, high = top;
            for (int row = top; row < bottom; row++) {
                if ((pixels[(row - top) * width + col] >> 8 & 255) < limit) {
                    count++; low = Math.min(low, row); high = row + 1;
                }
            }
            if (count >= height / 6) ink.union(left + col, low, left + col + 1, high);
        }
        if (ink.height() < height / 2 || ink.width() > height || ink.left - left > height / 2) return null;
        ink.inset(-height / 7, -height / 8);
        return ink.intersect(0, area.bottom, crop.getWidth(), crop.getHeight()) ? ink : null;
    }

    private static boolean repair(Context app, Map<Rect, Bitmap> images, List<PaddleLines.Line> lines) throws InterruptedException {
        TessBaseAPI engine = null;
        int retries = 0;
        boolean changed = false;
        try {
            for (int index = 0; index < lines.size() && retries < 3; index++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                var line = lines.get(index);
                if (line.text().matches(".*[0-9][.．][0-9]?")) continue;
                if (line.score() >= .55f && !line.text().isBlank()) continue;
                retries++;
                if (engine == null) {
                    engine = new TessBaseAPI();
                    if (!engine.init(ScreenOcr.models(app).getAbsolutePath(), "chi_sim+eng", TessBaseAPI.OEM_LSTM_ONLY)) break;
                    engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE);
                }
                engine.setImage(images.get(line.area()));
                String text = engine.getUTF8Text();
                float score = engine.meanConfidence() / 100f;
                if (text != null && !text.isBlank() && score > line.score()) {
                    lines.set(index, new PaddleLines.Line(line.area(), text.strip(), score));
                    changed = true;
                }
                engine.clear();
            }
        } catch (IOException | RuntimeException | LinkageError unavailable) { return changed; }
        finally { if (engine != null) engine.recycle(); }
        return changed;
    }

    static List<PaddleLines.Line> join(List<PaddleLines.Line> lines) {
        var result = new ArrayList<PaddleLines.Line>();
        var sorted = new ArrayList<>(lines);
        sorted.sort(Comparator.comparingInt(line -> line.area().centerY()));
        for (int index = 0; index < sorted.size();) {
            var anchor = sorted.get(index).area();
            int end = index + 1;
            while (end < sorted.size()) {
                var next = sorted.get(end).area();
                if (next.centerY() - anchor.centerY() > .42 * Math.min(anchor.height(), next.height())) break;
                end++;
            }
            var row = sorted.subList(index, end);
            row.sort(Comparator.comparingInt(line -> line.area().left));
            index = end;
            var bounds = new Rect();
            var content = new StringBuilder();
            float minimum = 1;
            for (var fragment : row) {
                if (fragment.text().isBlank()) continue;
                if (!bounds.isEmpty() && fragment.area().left - bounds.right > bounds.height() / 2) content.append(' ');
                bounds.union(fragment.area());
                content.append(fragment.text());
                minimum = Math.min(minimum, fragment.score());
            }
            if (content.length() == 0) continue;
            String text = content.toString();
            if (!result.isEmpty()) {
                var previous = result.get(result.size() - 1);
                String before = previous.text();
                boolean decimal = before.matches(".*[0-9][.．]") && text.matches("[0-9]{1,2}");
                boolean wrap = before.endsWith("+") || before.endsWith("＋") || before.endsWith("（") || before.endsWith("(")
                        || before.endsWith("、") || text.startsWith("、") || text.startsWith("+");
                if ((decimal || wrap) && bounds.top - previous.area().bottom < Math.min(bounds.height(), previous.area().height())) {
                    result.remove(result.size() - 1);
                    bounds.union(previous.area());
                    text = before + text;
                    minimum = Math.min(minimum, previous.score());
                }
            }
            result.add(new PaddleLines.Line(bounds, text, minimum));
        }
        return result;
    }
}
