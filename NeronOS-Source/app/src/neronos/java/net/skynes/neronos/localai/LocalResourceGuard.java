package net.skynes.neronos.localai;

import android.app.ActivityManager;
import android.content.Context;
import android.os.PowerManager;

/** Conservative preflight so a model load does not start under memory/thermal pressure. */
public final class LocalResourceGuard {
    public enum Reason { OK, LOW_MEMORY, THERMAL, UNAVAILABLE }
    public record Check(boolean allowed, Reason reason, long availableBytes, long requiredBytes) {}

    private static final long MIB = 1024L * 1024L;

    private LocalResourceGuard() {}

    /** Estimate includes the mapped GGUF, KV/context buffers and JNI/allocator headroom. */
    public static long requiredBytes(LocalModelSpec spec) {
        if (spec == null) throw new NullPointerException("spec");
        long model = Math.max(spec.sizeBytes(), 1L);
        long headroom = spec.minRamGb() <= 4 ? 384L * MIB : 512L * MIB;
        return Math.max(768L * MIB, model * 2L + headroom);
    }

    public static Check check(Context context, LocalModelSpec spec) {
        if (context == null) return new Check(false, Reason.UNAVAILABLE, 0, requiredBytes(spec));
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return new Check(false, Reason.UNAVAILABLE, 0, requiredBytes(spec));
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        long required = requiredBytes(spec);
        if (memory.lowMemory || memory.availMem < required) {
            return new Check(false, Reason.LOW_MEMORY, memory.availMem, required);
        }
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power != null && android.os.Build.VERSION.SDK_INT >= 29
                && power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
            return new Check(false, Reason.THERMAL, memory.availMem, required);
        }
        return new Check(true, Reason.OK, memory.availMem, required);
    }
}
