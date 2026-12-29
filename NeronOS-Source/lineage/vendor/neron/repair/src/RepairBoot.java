package net.skynes.neronos.repair;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class RepairBoot extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction())
                && !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                new RepairPlatform(context).prepareGuest();
            } catch (RuntimeException failure) {
                Log.e("NeronRepair", "Guest initialization failed", failure);
            } finally {
                pending.finish();
            }
        }, "RepairBoot").start();
    }
}
