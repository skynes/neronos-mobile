package net.skynes.neronos.system;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;

final class InferenceWindow {
    private final Handler timer = new Handler(Looper.getMainLooper());
    private Lease current;
    private boolean closed;

    private final class Lease implements IBinder.DeathRecipient, Runnable {
        final IBinder owner;
        final int pid;
        final Binder token = new Binder();

        Lease(IBinder owner, int pid) {
            this.owner = owner;
            this.pid = pid;
        }

        @Override public void binderDied() { timer.post(this); }
        @Override public void run() { release(this); }

        boolean set(boolean enable) {
            try {
                Object manager = ActivityManager.class.getMethod("getService").invoke(null);
                Class.forName("android.app.IActivityManager").getMethod("setProcessImportant",
                        IBinder.class, int.class, boolean.class, String.class)
                        .invoke(manager, token, pid, enable, "NeronInference");
                return true;
            } catch (ReflectiveOperationException | RuntimeException failure) {
                android.util.Log.w("NeronCpu", "importance unavailable: " + failure.getClass().getSimpleName());
                return false;
            }
        }
    }

    synchronized boolean change(Context context, IBinder owner, int pid, boolean acquire) {
        if (closed || owner == null || pid <= 0) return false;
        if (!acquire) return current != null && current.owner == owner && current.pid == pid && release(current);
        if (current != null || context.checkSelfPermission("android.permission.SET_PROCESS_LIMIT") != PackageManager.PERMISSION_GRANTED) return false;
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power == null || power.isPowerSaveMode() || power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) return false;
        Lease lease = new Lease(owner, pid);
        try { owner.linkToDeath(lease, 0); }
        catch (RemoteException dead) { return false; }
        if (!lease.set(true)) {
            owner.unlinkToDeath(lease, 0);
            return false;
        }
        current = lease;
        if (timer.postDelayed(lease, 30_000)) return true;
        release(lease);
        return false;
    }

    private synchronized boolean release(Lease lease) {
        if (current != lease) return false;
        timer.removeCallbacks(lease);
        if (!lease.set(false)) {
            timer.postDelayed(lease, 1000);
            return false;
        }
        current = null;
        lease.owner.unlinkToDeath(lease, 0);
        return true;
    }

    synchronized void close() {
        closed = true;
        if (current != null) release(current);
    }
}
