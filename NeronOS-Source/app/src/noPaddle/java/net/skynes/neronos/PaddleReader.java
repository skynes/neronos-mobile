package net.skynes.neronos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import java.util.concurrent.ScheduledExecutorService;

final class PaddleReader {
    static void release() {}
    static ScreenOcr.Reading read(Context app, Bitmap crop, Rect area, boolean share, ScheduledExecutorService worker,
                                  ScreenOcr.History history) { return null; }
}
