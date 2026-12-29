package net.skynes.neronos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class PaddleDetector {
    record Box(Rect area, float slope) {}
    private static OrtSession session;

    static void release() {
        var previous = session;
        session = null;
        if (previous != null) try { previous.close(); } catch (OrtException ignored) {}
    }

    static List<Box> detect(Context app, Bitmap image) throws IOException, OrtException {
        var environment = OrtEnvironment.getEnvironment();
        if (session == null) {
            try (var input = app.getAssets().open("paddle/det.onnx"); var options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(3);
                session = environment.createSession(input.readAllBytes(), options);
            }
        }
        float scale = 960f / Math.max(image.getWidth(), image.getHeight());
        int width = 32 * Math.max(1, Math.round(image.getWidth() * scale / 32));
        int height = 32 * Math.max(1, Math.round(image.getHeight() * scale / 32));
        int size = width * height;
        var scaled = Bitmap.createScaledBitmap(image, width, height, true);
        int[] pixels = new int[size];
        try { scaled.getPixels(pixels, 0, width, 0, 0, width, height); }
        finally { if (scaled != image) scaled.recycle(); }
        float[] channels = new float[3 * size];
        for (int index = 0; index < size; index++) {
            int color = pixels[index];
            channels[index] = ((color & 255) / 255f - .485f) / .229f;
            channels[size + index] = ((color >> 8 & 255) / 255f - .456f) / .224f;
            channels[size * 2 + index] = ((color >> 16 & 255) / 255f - .406f) / .225f;
        }
        try (var tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(channels), new long[]{1, 3, height, width});
             var output = session.run(Map.of(session.getInputNames().iterator().next(), tensor))) {
            var scores = ((OnnxTensor) output.get(0)).getFloatBuffer();
            if (scores.remaining() != size) throw new IllegalStateException("Unexpected detection map");
            float[] mask = new float[size];
            scores.get(mask);
            return components(mask, width, height, image.getWidth(), image.getHeight());
        }
    }

    static List<Box> components(float[] mask, int width, int height, int wide, int tall) {
        var boxes = new ArrayList<Box>();
        int[] queue = new int[mask.length];
        float horizontal = (float) wide / width, vertical = (float) tall / height;
        for (int start = 0; start < mask.length; start++) {
            if (mask[start] < .3f) continue;
            int count = 1, left = width, right = 0, top = height, bottom = 0;
            double sumX = 0, sumY = 0, square = 0, product = 0, strength = mask[start];
            queue[0] = start;
            mask[start] = 0;
            for (int head = 0; head < count; head++) {
                int col = queue[head] % width, row = queue[head] / width;
                left = Math.min(left, col); right = Math.max(right, col);
                top = Math.min(top, row); bottom = Math.max(bottom, row);
                sumX += col; sumY += row; square += col * col; product += col * row;
                for (int near = Math.max(0, row - 1); near <= Math.min(height - 1, row + 1); near++) {
                    for (int next = Math.max(0, col - 1); next <= Math.min(width - 1, col + 1); next++) {
                        int index = near * width + next;
                        if (mask[index] >= .3f) {
                            queue[count++] = index;
                            strength += mask[index];
                            mask[index] = 0;
                        }
                    }
                }
            }
            if (count < 24 || strength < .6 * count || bottom - top < 4 || right - left < 4) continue;
            double slope = right - left > 2 * (bottom - top)
                    ? (product - sumX * sumY / count) / (square - sumX * sumX / count) : 0;
            if (Math.abs(slope) > .3) slope = 0;
            double center = (left + right) * .5, low = height, high = 0;
            for (int index = 0; index < count; index++) {
                double level = queue[index] / width - slope * (queue[index] % width - center);
                low = Math.min(low, level); high = Math.max(high, level);
            }
            double pad = .63 * (high - low + 1);
            var bounds = new Rect(Math.max(0, (int) ((left - pad) * horizontal)), Math.max(0, (int) ((low - pad) * vertical)),
                    Math.min(wide, (int) ((right + 1 + pad) * horizontal)), Math.min(tall, (int) ((high + 1 + pad) * vertical)));
            if (!bounds.isEmpty()) boxes.add(new Box(bounds, (float) slope * vertical / horizontal));
        }
        boxes.sort(Comparator.comparingInt(box -> box.area().centerY()));
        return boxes;
    }

    static Bitmap straighten(Bitmap source, Box box) {
        var area = box.area();
        var row = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888);
        var canvas = new Canvas(row);
        canvas.drawColor(0xffffffff);
        canvas.skew(0, -box.slope());
        canvas.drawBitmap(source, -area.left, -area.top + box.slope() * area.width() / 2, new Paint(Paint.FILTER_BITMAP_FLAG));
        return row;
    }
}
