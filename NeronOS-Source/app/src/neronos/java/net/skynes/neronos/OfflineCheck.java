package net.skynes.neronos;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

/** Read-only. Airplane mode alone is insufficient if a Wi-Fi connection is still active. */
final class OfflineCheck implements AutoCloseable {
    private final ConnectivityManager connectivity;
    private final ContentResolver resolver;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private boolean listening;

    private final ConnectivityManager.NetworkCallback networks = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { notifyChange(); }
        @Override public void onLost(Network network) { notifyChange(); }
    };
    private final ContentObserver airplane = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { notifyChange(); }
    };

    OfflineCheck(Context context, Runnable changed) {
        this.changed = changed;
        connectivity = context.getSystemService(ConnectivityManager.class);
        resolver = context.getContentResolver();
    }

    void listen() {
        if (listening) return;
        try {
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),
                    false, airplane);
            connectivity.registerDefaultNetworkCallback(networks, main);
            listening = true;
        } catch (RuntimeException unavailable) {
            resolver.unregisterContentObserver(airplane);
        }
    }

    private void notifyChange() { if (listening) changed.run(); }

    boolean offline() {
        try {
            return listening && Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                    && connectivity.getActiveNetwork() == null;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override public void close() {
        if (!listening) return;
        listening = false;
        resolver.unregisterContentObserver(airplane);
        connectivity.unregisterNetworkCallback(networks);
    }
}
