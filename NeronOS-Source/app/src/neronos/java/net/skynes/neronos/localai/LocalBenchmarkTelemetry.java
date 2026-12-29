package net.skynes.neronos.localai;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.PowerManager;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Low-overhead local benchmark telemetry; no data leaves the device. */
public final class LocalBenchmarkTelemetry {
    public record Sample(long timeMs, long availableRamBytes, int processPssKb,
                         int thermalStatus, int batteryPercent, boolean charging) {}

    public record Report(Sample before, Sample after, long minAvailableRamBytes,
                         int peakProcessPssKb, int maxThermalStatus) {
        public long durationMs() { return Math.max(0, after.timeMs() - before.timeMs()); }
    }

    private LocalBenchmarkTelemetry() {}

    public static Sampler start(Context context) {
        return new Sampler(context);
    }

    public static final class Sampler implements AutoCloseable {
        private final Context context;
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "neron-local-ai-telemetry");
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.setDaemon(true);
            return thread;
        });
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicLong minRam = new AtomicLong(Long.MAX_VALUE);
        private final AtomicInteger peakPss = new AtomicInteger();
        private final AtomicInteger maxThermal = new AtomicInteger(-1);
        private final AtomicBoolean powerChanged = new AtomicBoolean();
        private final AtomicBoolean powerSaver = new AtomicBoolean();
        private final Sample before;
        private volatile Report result;

        private Sampler(Context context) {
            if (context == null) throw new NullPointerException("context");
            this.context = context.getApplicationContext();
            before = sample(this.context);
            observe(before);
            executor.scheduleAtFixedRate(this::tick, 250, 250, TimeUnit.MILLISECONDS);
        }

        private void tick() {
            if (!closed.get()) observe(sample(context));
        }

        private void observe(Sample value) {
            if (before.charging() != value.charging()) powerChanged.set(true);
            PowerManager power = context.getSystemService(PowerManager.class);
            if (power == null || power.isPowerSaveMode()) powerSaver.set(true);
            minRam.accumulateAndGet(value.availableRamBytes(), Math::min);
            peakPss.accumulateAndGet(value.processPssKb(), Math::max);
            maxThermal.accumulateAndGet(value.thermalStatus(), Math::max);
        }

        public boolean powerChanged() { return powerChanged.get(); }
        public boolean powerSaver() { return powerSaver.get(); }
        public boolean overheated() { return maxThermal.get() >= PowerManager.THERMAL_STATUS_SEVERE; }

        public synchronized Report stop() {
            if (result != null) return result;
            closed.set(true);
            Sample after = sample(context);
            observe(after);
            executor.shutdownNow();
            result = new Report(before, after, minRam.get(), peakPss.get(), maxThermal.get());
            return result;
        }

        @Override public void close() { stop(); }
    }

    static Sample sample(Context context) {
        long available = 0;
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager != null) {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            manager.getMemoryInfo(info);
            available = info.availMem;
        }
        Debug.MemoryInfo process = new Debug.MemoryInfo();
        Debug.getMemoryInfo(process);
        int thermal = -1;
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power != null && android.os.Build.VERSION.SDK_INT >= 29) {
            thermal = power.getCurrentThermalStatus();
        }
        int battery = -1;
        boolean charging = false;
        BatteryManager batteries = context.getSystemService(BatteryManager.class);
        if (batteries != null) battery = batteries.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        Intent state = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state != null) {
            charging = state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        } else {
            battery = -1;
        }
        return new Sample(android.os.SystemClock.elapsedRealtime(), available, process.getTotalPss(), thermal, battery, charging);
    }
}
