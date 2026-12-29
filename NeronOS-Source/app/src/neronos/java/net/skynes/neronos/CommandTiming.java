package net.skynes.neronos;

import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.atomic.AtomicLong;

public final class CommandTiming {
    private static final AtomicLong sequence = new AtomicLong();
    private final long id = sequence.incrementAndGet();
    private final long start = SystemClock.elapsedRealtime();

    public void mark(String stage) {
        Log.i("NeronCommand", "id=" + id + " ms=" + (SystemClock.elapsedRealtime() - start) + " stage=" + stage);
    }
}
