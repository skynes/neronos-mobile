package net.skynes.neronos;

import android.graphics.Bitmap;
import android.graphics.Rect;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtException;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;

final class PaddleLines {
    record Line(Rect area, String text, float score) {}

    static List<Rect> bands(Bitmap image) {
        int width = image.getWidth(), height = image.getHeight();
        var bands = new ArrayList<Rect>();
        if (width < 96 || height < 32 || (long) width * height > 4000000) return bands;
        int[] pixels = new int[width * height];
        image.getPixels(pixels, 0, width, 0, 0, width, height);
        int step = Math.max(4, Math.min(width, height) / 60);
        int[] counts = new int[height];
        for (int row = step; row < height - step; row++) {
            for (int col = step; col < width - step; col++) {
                int index = row * width + col;
                int value = green(pixels[index]);
                boolean stroke = value < 145 && (Math.min(green(pixels[index - step]), green(pixels[index + step])) > value + 45
                        || Math.min(green(pixels[index - step * width]), green(pixels[index + step * width])) > value + 45);
                pixels[index] = pixels[index] & 0xffffff | (stroke ? 0xff000000 : 0);
                if (stroke) counts[row]++;
            }
        }
        int start = -1, last = -1;
        for (int row = step; row <= height; row++) {
            if (row < height && counts[row] >= Math.max(5, width / 55)) {
                if (start < 0) start = row;
                last = row;
            } else if (start >= 0 && (row == height || row - last > step)) {
                int tall = last - start + 1;
                if (tall >= Math.max(10, step * 2)) {
                    int left = width, right = 0;
                    for (int col = step; col < width - step; col++) {
                        int ink = 0;
                        for (int scan = start; scan <= last; scan++) if (pixels[scan * width + col] < 0) ink++;
                        if (ink >= Math.max(3, tall / 14)) { left = Math.min(left, col); right = col + 1; }
                    }
                    int pad = Math.max(4, tall / 6);
                    if (right - left >= tall) bands.add(new Rect(Math.max(0, left - pad), Math.max(0, start - pad),
                            Math.min(width, right + pad), Math.min(height, last + pad + 1)));
                }
                start = -1;
            }
        }
        return bands;
    }

    private static int green(int pixel) { return pixel >> 8 & 255; }

    static Line best(PaddleReader.Model model, Bitmap image, Rect area) throws OrtException {
        var first = read(model, image, area, 1.5f);
        if (first.score() >= .85f || Thread.currentThread().isInterrupted()) return first;
        var second = read(model, image, area, 1.625f);
        var winner = second.score() > first.score() ? second : first;
        var alternative = winner == first ? second : first;
        if (!needsDigitCheck(winner, alternative) || Thread.currentThread().isInterrupted()) return winner;
        return confirm(winner, alternative, read(model, image, area, 1.125f));
    }

    static boolean needsDigitCheck(Line winner, Line alternative) {
        return alternative.text().codePoints().filter(Character::isDigit).count()
                > winner.text().codePoints().filter(Character::isDigit).count();
    }

    static Line confirm(Line winner, Line alternative, Line check) {
        return check.text().equals(alternative.text()) ? alternative : winner;
    }

    static Line printed(PaddleReader.Model model, Bitmap row, Rect area) {
        try {
            var first = read(model, row, new Rect(0, 0, row.getWidth(), row.getHeight()), 1f);
            if (first.score() < .88f && !Thread.currentThread().isInterrupted()) {
                var clean = PhotoOcr.enhance(row);
                try {
                    var second = read(model, clean, new Rect(0, 0, clean.getWidth(), clean.getHeight()), 1.25f);
                    if (second.score() > first.score()) first = second;
                } finally { clean.recycle(); }
            }
            return new Line(area, first.text(), first.score());
        } catch (OrtException failed) { throw new IllegalStateException(failed); }
    }

    static Line read(PaddleReader.Model model, Bitmap image, Rect area, float aspect) throws OrtException {
        var alphabet = model.alphabet();
        int width = Math.min(960, Math.max(1, Math.round(area.width() * 48f * aspect / area.height())));
        int stride = Math.max(320, (width + 31) / 32 * 32);
        var crop = Bitmap.createBitmap(image, area.left, area.top, area.width(), area.height());
        float[] values;
        try {
            var scaled = Bitmap.createScaledBitmap(crop, width, 48, true);
            try {
                int[] colors = new int[width * 48];
                scaled.getPixels(colors, 0, width, 0, 0, width, 48);
                if (model.nativeHandle() != 0) {
                    var pairs = NcnnOcr.predict(model.nativeHandle(), colors, width, stride, alphabet.length());
                    return decodePairs(area, pairs, alphabet);
                }
                values = new float[3 * stride * 48];
                for (int channel = 0; channel < 3; channel++) {
                    for (int row = 0; row < 48; row++) {
                        for (int col = 0; col < width; col++) {
                            int color = colors[row * width + col] >> (8 * channel) & 255;
                            values[(channel * 48 + row) * stride + col] = color / 127.5f - 1;
                        }
                    }
                }
            } finally { if (scaled != crop) scaled.recycle(); }
        } finally { if (crop != image) crop.recycle(); }
        var session = model.session();
        try (var input = OnnxTensor.createTensor(model.environment(), FloatBuffer.wrap(values), new long[]{1, 3, 48, stride});
             var outputs = session.run(Collections.singletonMap(session.getInputNames().iterator().next(), input))) {
            var tensor = (OnnxTensor) outputs.get(0);
            var probabilities = tensor.getFloatBuffer();
            int classes = alphabet.length();
            if (tensor.getInfo().getShape()[2] != classes) throw new IllegalStateException("Unexpected alphabet");
            return decode(area, probabilities, alphabet);
        }
    }

    static Line decode(Rect area, FloatBuffer probabilities, JSONArray alphabet) {
        int classes = alphabet.length();
        if (classes < 2 || probabilities.remaining() % classes != 0) throw new IllegalStateException("Unexpected output");
        var scores = new float[classes];
        var pairs = new float[2 * (probabilities.remaining() / classes)];
        int offset = 0;
        while (probabilities.remaining() >= classes) {
            probabilities.get(scores);
            int best = 0;
            float confidence = scores[0];
            for (int label = 1; label < classes; label++) {
                float probability = scores[label];
                if (probability > confidence) { confidence = probability; best = label; }
            }
            pairs[offset++] = best;
            pairs[offset++] = confidence;
        }
        return decodePairs(area, pairs, alphabet);
    }

    static Line decodePairs(Rect area, float[] pairs, JSONArray alphabet) {
        if (pairs == null || pairs.length == 0 || pairs.length % 2 != 0) throw new IllegalStateException("Invalid OCR output");
        var text = new StringBuilder();
        int previous = 0, count = 0;
        float score = 0;
        for (int offset = 0; offset < pairs.length; offset += 2) {
            int best = (int) pairs[offset];
            float confidence = pairs[offset + 1];
            if (best != pairs[offset] || best < 0 || best >= alphabet.length() || !(confidence >= 0 && confidence <= 1.001f))
                throw new IllegalStateException("Invalid OCR label");
            if (best != 0 && best != previous) {
                text.append(alphabet.optString(best));
                score += confidence;
                count++;
            }
            previous = best;
        }
        return new Line(area, text.toString().strip(), score / Math.max(1, count));
    }
}
