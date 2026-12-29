package net.skynes.neronos.system;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Looper;
import net.skynes.neronos.bridge.INetworkThreshold;
import net.skynes.neronos.bridge.ISimGrant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class NetworkThreshold {
    private static final String PACKAGE = "net.skynes.neronos.networkpolicy";
    private static final ComponentName SERVICE = new ComponentName(PACKAGE, PACKAGE + ".ThresholdService");
    private static final String UNAVAILABLE = "{\"status\":\"policy_permission_required\"}";

    static String change(Context app, int target, String action, long value, ISimGrant grant) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return UNAVAILABLE;
        PackageManager packages = app.getPackageManager();
        try {
            var service = packages.getServiceInfo(SERVICE, 0);
            if ((service.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || packages.checkSignatures("android", PACKAGE) != PackageManager.SIGNATURE_MATCH
                    || !"net.skynes.neronos.system.permission.BIND_NERON".equals(service.permission)) return UNAVAILABLE;
        } catch (PackageManager.NameNotFoundException missing) { return UNAVAILABLE; }
        var connected = new CompletableFuture<IBinder>();
        var connection = new ServiceConnection() {
            public void onServiceConnected(ComponentName name, IBinder binder) {
                connected.complete(SERVICE.equals(name) ? binder : null);
            }
            public void onServiceDisconnected(ComponentName name) { connected.complete(null); }
            public void onNullBinding(ComponentName name) { connected.complete(null); }
            public void onBindingDied(ComponentName name) { connected.complete(null); }
        };
        try {
            if (!app.bindService(new Intent().setComponent(SERVICE), connection, Context.BIND_AUTO_CREATE)) return UNAVAILABLE;
            IBinder binder = connected.get(3, TimeUnit.SECONDS);
            if (binder == null || !grant.active()) return UNAVAILABLE;
            return INetworkThreshold.Stub.asInterface(binder).change(target, action, value, grant);
        } catch (java.util.concurrent.TimeoutException timeout) { return UNAVAILABLE; }
        finally {
            try { app.unbindService(connection); }
            catch (IllegalArgumentException notRegistered) { }
        }
    }
}
