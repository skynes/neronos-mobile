package net.skynes.neronos;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.INeronSystemV2;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class InferenceBoost implements AutoCloseable, ServiceConnection {
    private static final ComponentName TARGET = new ComponentName(BridgePolicy.SYSTEM, BridgePolicy.SERVICE);
    private final Context app;
    private final IBinder owner = new Binder();
    private final CompletableFuture<INeronSystemV2> ready = new CompletableFuture<>();
    private INeronSystemV2 service;
    private boolean bound;

    private InferenceBoost(Context context) { app = context.getApplicationContext(); }

    static InferenceBoost acquire(Context context) {
        if (Looper.getMainLooper().isCurrentThread()) return null;
        var boost = new InferenceBoost(context);
        try {
            if (!SystemLink.INSTANCE.trusted(boost.app)) return null;
            boost.bound = boost.app.bindService(new Intent(BridgeV2.ACTION_BIND).setComponent(TARGET),
                    boost, Context.BIND_AUTO_CREATE);
            if (!boost.bound) return null;
            var api = boost.ready.get(750, TimeUnit.MILLISECONDS);
            if (api != null && SystemLink.INSTANCE.trusted(boost.app) && api.getProtocol() == BridgeV2.PROTOCOL
                    && api.inferenceWindow(boost.owner, true)) {
                boost.service = api;
                return boost;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RemoteException | RuntimeException | java.util.concurrent.ExecutionException
                 | java.util.concurrent.TimeoutException unavailable) {
            android.util.Log.d("NeronCpu", "inference window unavailable");
        } finally {
            if (boost.service == null) boost.close();
        }
        return null;
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        ready.complete(TARGET.equals(name) ? INeronSystemV2.Stub.asInterface(binder) : null);
    }
    @Override public void onServiceDisconnected(ComponentName name) { ready.complete(null); }
    @Override public void onNullBinding(ComponentName name) { ready.complete(null); }
    @Override public void onBindingDied(ComponentName name) { ready.complete(null); }

    @Override public void close() {
        if (!bound) return;
        bound = false;
        try {
            if (service != null) service.inferenceWindow(owner, false);
        } catch (RemoteException | RuntimeException unavailable) {
            android.util.Log.d("NeronCpu", "inference window disconnected");
        } finally {
            try { app.unbindService(this); } catch (IllegalArgumentException ignored) {}
        }
    }
}
