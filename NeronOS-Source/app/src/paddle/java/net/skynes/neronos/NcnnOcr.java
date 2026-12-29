package net.skynes.neronos;

import android.content.res.AssetManager;

final class NcnnOcr {
    static { System.loadLibrary("neron_ocr"); }

    static native long open(AssetManager assets);
    static native void close(long handle);
    static native float[] predict(long handle, int[] colors, int width, int stride, int classes);
}
