package net.skynes.neronos.vision;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.UUID;

/** Only the normalized pixels of one camera frame enter the review screen. */
public final class VisionProvider {
    private VisionProvider() {}

    public record Region(int left, int top, int right, int bottom) {}

    public record Frame(UUID id, Bitmap preview, byte[] jpeg, java.util.List<Region> regions) implements AutoCloseable {
        public Frame(UUID id, Bitmap preview, byte[] jpeg) { this(id, preview, jpeg, java.util.List.of()); }
        @Override public void close() {
            Arrays.fill(jpeg, (byte) 0);
            preview.recycle();
        }
        @Override public String toString() { return "Frame"; }
    }

    public static Frame prepare(byte[] raw, int rotation) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, options);
        int edge = Math.max(options.outHeight, options.outWidth);
        if (edge <= 0 || edge > 16384 || options.outWidth <= 0 || options.outHeight <= 0
                || !"image/jpeg".equals(options.outMimeType) || rotation % 90 != 0) throw new IllegalArgumentException();
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (edge / options.inSampleSize > 2048) options.inSampleSize *= 2;
        Bitmap decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, options);
        if (decoded == null) throw new IllegalArgumentException();
        try {
            Matrix orientation = new Matrix();
            float scale = Math.min(1f, 1024f / Math.max(decoded.getWidth(), decoded.getHeight()));
            orientation.setScale(scale, scale);
            orientation.postRotate(rotation);
            Bitmap image = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), orientation, true);
            try {
                for (int quality : new int[] {85, 70, 50, 35}) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    if (image.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= 512 * 1024) {
                        byte[] jpeg = bytes.toByteArray();
                        Bitmap preview = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                        if (preview != null) return new Frame(UUID.randomUUID(), preview, jpeg);
                    }
                }
                throw new IllegalArgumentException();
            } finally {
                if (image != decoded) image.recycle();
            }
        } finally {
            decoded.recycle();
        }
    }

    /** Mean colour and brightness only. No object classifier is shipped with this build. */
    public record Summary(int rgb, int brightness) {}

    public static Summary local(Bitmap image) {
        long r = 0, g = 0, b = 0, count = 0;
        int step = Math.max(1, Math.max(image.getHeight(), image.getWidth()) / 64);
        for (int y = 0; y < image.getHeight(); y += step) {
            for (int x = 0; x < image.getWidth(); x += step) {
                int pixel = image.getPixel(x, y);
                r += Color.red(pixel);
                g += Color.green(pixel);
                b += Color.blue(pixel);
                count++;
            }
        }
        return new Summary(Color.rgb((int) (r / count), (int) (g / count), (int) (b / count)) & 0xffffff,
                (int) Math.round((0.2126 * r + 0.7152 * g + 0.0722 * b) / (count * 2.55)));
    }
}
