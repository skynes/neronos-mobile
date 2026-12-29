package net.skynes.neronos;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.util.Base64;

import java.io.ByteArrayOutputStream;

final class PhotoOcr {
    static Rect paper(Bitmap image) {
        int width = image.getWidth(), height = image.getHeight();
        var whole = new Rect(0, 0, width, height);
        if (width < 96 || height < 96) return whole;
        int step = Math.max(2, Math.max(width, height) / 300);
        int columns = (width + step - 1) / step;
        int[] samples = new int[columns * ((height + step - 1) / step)];
        int[] scan = new int[width];
        int[] histogram = new int[17 * 17];
        int peak = 0;
        for (int row = 0; row < height; row += step) {
            image.getPixels(scan, 0, width, 0, row, width, 1);
            for (int col = 0; col < width; col += step) {
                int pixel = scan[col];
                samples[row / step * columns + col / step] = pixel;
                int green = Color.green(pixel);
                if (green < 110) continue;
                int bin = (8 + (Color.red(pixel) - green) / 32) * 17 + 8 + (Color.blue(pixel) - green) / 32;
                if (++histogram[bin] > histogram[peak]) peak = bin;
            }
        }
        int redOffset = (peak / 17 - 8) * 32, blueOffset = (peak % 17 - 8) * 32;
        int start = -1, top = 0, bottom = 0;
        for (int row = 0; row < height; row += step) {
            int count = 0;
            for (int col = 0; col < width; col += step) {
                if (surface(samples[row / step * columns + col / step], redOffset, blueOffset)) count++;
            }
            if (count * 2 < columns) { start = -1; continue; }
            if (start < 0) start = row;
            if (row + step - start > bottom - top) { top = start; bottom = Math.min(height, row + step); }
        }
        if (bottom - top < height / 8) return whole;
        int left = width, right = 0;
        for (int col = 0; col < width; col += step) {
            int count = 0;
            for (int row = top; row < bottom; row += step) {
                if (surface(samples[row / step * columns + col / step], redOffset, blueOffset)) count++;
            }
            if (count * step * 2 >= bottom - top) {
                left = Math.min(left, col);
                right = col + step;
            }
        }
        if (right - left < width / 3) return whole;
        int pad = Math.max(step, Math.min(width, height) / 20);
        if (height > width && left <= pad && right >= width - pad && bottom - top < height / 2) return whole;
        return new Rect(Math.max(0, left - pad), Math.max(0, top - pad), Math.min(width, right + pad), Math.min(height, bottom + pad));
    }

    private static boolean surface(int pixel, int redOffset, int blueOffset) {
        int green = Color.green(pixel);
        return green >= 100 && Math.abs(Color.red(pixel) - green - redOffset) < 42
                && Math.abs(Color.blue(pixel) - green - blueOffset) < 44;
    }

    static Bitmap enhance(Bitmap source) {
        int width = source.getWidth(), height = source.getHeight();
        float scale = Math.min(2f, 1600f / Math.max(width, height));
        var scaled = Bitmap.createScaledBitmap(source, Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), true);
        try {
            int wide = scaled.getWidth(), tall = scaled.getHeight();
            int[] pixels = new int[wide * tall];
            scaled.getPixels(pixels, 0, wide, 0, 0, wide, tall);
            int[] sums = new int[(wide + 1) * (tall + 1)];
            for (int row = 0; row < tall; row++) {
                int sum = 0;
                for (int col = 0; col < wide; col++) {
                    sum += Color.green(pixels[row * wide + col]);
                    sums[(row + 1) * (wide + 1) + col + 1] = sums[row * (wide + 1) + col + 1] + sum;
                }
            }
            int radius = Math.max(12, Math.min(wide, tall) / 35);
            for (int row = 0; row < tall; row++) {
                int top = Math.max(0, row - radius), bottom = Math.min(tall, row + radius + 1);
                for (int col = 0; col < wide; col++) {
                    int left = Math.max(0, col - radius), right = Math.min(wide, col + radius + 1);
                    int sum = sums[bottom * (wide + 1) + right] - sums[top * (wide + 1) + right]
                            - sums[bottom * (wide + 1) + left] + sums[top * (wide + 1) + left];
                    int mean = sum / ((right - left) * (bottom - top));
                    int index = row * wide + col;
                    int gray = Math.max(0, Math.min(255, 300 + 5 * (Color.green(pixels[index]) - mean)));
                    pixels[index] = Color.rgb(gray, gray, gray);
                }
            }
            return Bitmap.createBitmap(pixels, wide, tall, Bitmap.Config.ARGB_8888);
        } finally { if (scaled != source) scaled.recycle(); }
    }

    static String preview(Bitmap image) {
        float scale = Math.min(1f, 1280f / Math.max(image.getWidth(), image.getHeight()));
        var preview = Bitmap.createScaledBitmap(image, Math.max(1, Math.round(image.getWidth() * scale)), Math.max(1, Math.round(image.getHeight() * scale)), true);
        try {
            var buffer = new ByteArrayOutputStream();
            for (int quality : new int[]{90, 70, 45}) {
                buffer.reset();
                if (preview.compress(Bitmap.CompressFormat.JPEG, quality, buffer) && buffer.size() <= 240000)
                    return Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP);
            }
            return null;
        } finally { if (preview != image) preview.recycle(); }
    }
}
