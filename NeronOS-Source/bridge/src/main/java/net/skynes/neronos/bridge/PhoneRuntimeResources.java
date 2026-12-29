package net.skynes.neronos.bridge;

import android.content.Context;
import android.app.ActivityManager;
import android.os.PowerManager;
import android.os.BatteryManager;
import android.os.StatFs;

/** Broker-side only. Never forward power, thermal or low-memory flags to the agent. */
public final class PhoneRuntimeResources {
    private PhoneRuntimeResources() {}

    public static PhoneRuntimeBudget.Snapshot read(Context context) {
        var memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        var power = context.getSystemService(PowerManager.class);
        var battery = context.getSystemService(BatteryManager.class);
        var storage = new StatFs(context.getNoBackupFilesDir().getAbsolutePath());
        return new PhoneRuntimeBudget.Snapshot(Runtime.getRuntime().availableProcessors(),
                memory.availMem >> 20, (memory.threshold + 1048575L) >> 20, storage.getAvailableBytes() >> 20,
                battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), battery.isCharging(),
                power.getCurrentThermalStatus(), memory.lowMemory, power.isPowerSaveMode());
    }
}
