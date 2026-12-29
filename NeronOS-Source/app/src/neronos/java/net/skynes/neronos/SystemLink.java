package net.skynes.neronos;

import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.RemoteException;

import androidx.core.content.ContextCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import com.f2p.neron.App;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.INeronSystem;
import net.skynes.neronos.bridge.INeronSystemV2;
import net.skynes.neronos.bridge.IShortcutGrant;
import net.skynes.neronos.bridge.NeronOperation;
import net.skynes.neronos.bridge.NeronResult;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Foreground process connection. The WebView can only see a sanitized cached snapshot. */
public final class SystemLink implements DefaultLifecycleObserver {
    public static final SystemLink INSTANCE = new SystemLink();
    private static final ComponentName TARGET = new ComponentName(BridgePolicy.SYSTEM, BridgePolicy.SERVICE);
    private final Executor io = Executors.newSingleThreadExecutor();
    private volatile INeronSystem remote;
    private volatile INeronSystemV2 remoteV2;
    private volatile Integer flags;
    private ServiceConnection binding;
    private ServiceConnection v2Binding;
    private Runnable listener;
    private boolean observing;
    private boolean reading;
    private boolean refreshPending;
    private volatile String pendingV2Request;

    // Only request a fresh snapshot. Never trust state supplied in an Intent.
    private final BroadcastReceiver wifiChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };
    private final AudioDeviceCallback audioChanges = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) { refresh(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) { refresh(); }
    };

    private SystemLink() {}

    boolean trusted(Context context) {
        PackageManager pm = context.getPackageManager();
        try {
            ServiceInfo service = pm.getServiceInfo(TARGET, 0);
            boolean preinstalled = (service.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean clientInRom = (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            return clientInRom == preinstalled && service.exported && service.enabled
                    && BridgePolicy.PERMISSION.equals(service.permission)
                    && pm.checkSignatures(context.getPackageName(), BridgePolicy.SYSTEM)
                        == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | SecurityException missing) {
            return false;
        }
    }

    @Override public void onStart(LifecycleOwner owner) {
        Context app = App.getApplication();
        if (binding != null || v2Binding != null || !trusted(app)) return;
        ServiceConnection v1 = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (binding != this) return;
                if (!TARGET.equals(name) || !trusted(app)) { release(); return; }
                remote = INeronSystem.Stub.asInterface(binder);
                ensureObservers();
                refresh();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (binding == this) disconnectedV1();
            }
            @Override public void onBindingDied(ComponentName name) {
                if (binding == this) release();
            }
            @Override public void onNullBinding(ComponentName name) {
                if (binding == this) release();
            }
        };
        ServiceConnection v2 = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (v2Binding != this) return;
                if (!TARGET.equals(name) || !trusted(app)) { release(); return; }
                INeronSystemV2 candidate = INeronSystemV2.Stub.asInterface(binder);
                try {
                    if (candidate.getProtocol() != INeronSystemV2.PROTOCOL) return;
                } catch (RemoteException | RuntimeException unavailable) {
                    return;
                }
                remoteV2 = candidate;
                ensureObservers();
                refresh();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (v2Binding == this) disconnectedV2();
            }
            @Override public void onBindingDied(ComponentName name) {
                if (v2Binding == this) release();
            }
            @Override public void onNullBinding(ComponentName name) {
                if (v2Binding == this) disconnectedV2();
            }
        };
        try {
            if (app.bindService(new Intent().setComponent(TARGET), v1, Context.BIND_AUTO_CREATE)) {
                binding = v1;
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
            disconnectedV1();
        }
        try {
            if (app.bindService(new Intent(BridgeV2.ACTION_BIND).setComponent(TARGET), v2,
                    Context.BIND_AUTO_CREATE)) {
                v2Binding = v2;
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
            disconnectedV2();
        }
    }

    @Override public void onStop(LifecycleOwner owner) { release(); }

    private void ensureObservers() {
        if (observing) return;
        Context app = App.getApplication();
        IntentFilter stateChanges = new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION);
        stateChanges.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        ContextCompat.registerReceiver(app, wifiChanges, stateChanges, ContextCompat.RECEIVER_NOT_EXPORTED);
        AudioManager audio = app.getSystemService(AudioManager.class);
        if (audio != null) audio.registerAudioDeviceCallback(audioChanges, null);
        observing = true;
    }

    private void release() {
        Context app = App.getApplication();
        if (binding != null) {
            try { app.unbindService(binding); } catch (IllegalArgumentException ignored) {}
            binding = null;
        }
        if (v2Binding != null) {
            try { app.unbindService(v2Binding); } catch (IllegalArgumentException ignored) {}
            v2Binding = null;
        }
        if (observing) {
            try { app.unregisterReceiver(wifiChanges); } catch (IllegalArgumentException ignored) {}
            AudioManager audio = app.getSystemService(AudioManager.class);
            if (audio != null) audio.unregisterAudioDeviceCallback(audioChanges);
            observing = false;
        }
        disconnected();
    }

    private void disconnected() {
        remote = null;
        remoteV2 = null;
        publish(null);
    }

    private void disconnectedV1() {
        remote = null;
        if (remoteV2 == null) publish(null);
    }

    private void disconnectedV2() {
        remoteV2 = null;
        if (remote == null) publish(null);
    }

    private void publish(Integer value) {
        flags = value;
        if (listener != null) listener.run();
    }

    void listen(Runnable callback) { listener = callback; }

    INeronSystemV2 operations() { return remoteV2; }

    public String readBatteryUsage(int hours, int ago, int offset) {
        return withService(service -> service.readBatteryUsage(hours, ago, offset));
    }

    public String readSimStatus() {
        return withService(INeronSystemV2::readSimStatus);
    }

    String[] readPowerGestures() {
        return withService(INeronSystemV2::readPowerGestures);
    }

    NeronResult requestPowerGesture(String id, String change) {
        return withService(service -> service.requestPowerGesture(id, change), true);
    }

    public String provisionEsim(String scope, String id, String code, String nickname, boolean roaming,
                                java.util.function.BooleanSupplier allowed) {
        return withService(service -> allowed.getAsBoolean()
                ? service.provisionEsim(scope, id, code, nickname, roaming, simGrant(allowed)) : null);
    }

    public String readWifi() {
        return withService(service -> service.readWifi());
    }

    public String connectWifi(String ssid, String password, java.util.function.BooleanSupplier allowed) {
        return withService(service -> allowed.getAsBoolean() ? service.connectWifi(ssid, password, simGrant(allowed)) : null);
    }

    public String simTraffic(int target, String action, long value, long end, java.util.function.BooleanSupplier allowed) {
        return withService(service -> allowed.getAsBoolean()
                ? service.simTraffic(target, action, value, end, simGrant(allowed)) : null);
    }

    public String changeEsim(String scope, String id, String action, int target, java.util.function.BooleanSupplier allowed) {
        return withService(service -> allowed.getAsBoolean()
                ? service.changeEsim(scope, id, action, target, simGrant(allowed)) : null);
    }

    private static net.skynes.neronos.bridge.ISimGrant simGrant(java.util.function.BooleanSupplier allowed) {
        return new net.skynes.neronos.bridge.ISimGrant.Stub() {
            @Override public boolean active() {
                long identity = android.os.Binder.clearCallingIdentity();
                try { return allowed.getAsBoolean(); }
                finally { android.os.Binder.restoreCallingIdentity(identity); }
            }
        };
    }

    public String esimProgress(String scope, String id) {
        return withService(service -> service.esimProgress(scope, id));
    }

    public String[] readShortcuts(String query, int offset) {
        return withService(service -> service.readShortcuts(query, offset));
    }

    public boolean startShortcut(String token, java.util.function.BooleanSupplier allowed) {
        var unused = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            return Boolean.TRUE.equals(withService(service -> service.startShortcut(token, new IShortcutGrant.Stub() {
                @Override public boolean consume() {
                    if (!unused.compareAndSet(true, false)) return false;
                    long identity = android.os.Binder.clearCallingIdentity();
                    try { return allowed.getAsBoolean(); }
                    finally { android.os.Binder.restoreCallingIdentity(identity); }
                }
            })));
        } finally {
            unused.set(false);
        }
    }

    interface ServiceCall<Result> {
        Result invoke(INeronSystemV2 service) throws RemoteException;
    }

    <Result> Result withService(ServiceCall<Result> call) {
        return withService(call, false);
    }

    private <Result> Result withService(ServiceCall<Result> call, boolean keepForConfirmation) {
        var service = keepForConfirmation ? null : operations();
        var app = App.getApplication();
        var ready = new java.util.concurrent.CompletableFuture<INeronSystemV2>();
        var connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                ready.complete(TARGET.equals(name) ? INeronSystemV2.Stub.asInterface(binder) : null);
            }
            @Override public void onServiceDisconnected(ComponentName name) { ready.complete(null); }
        };
        boolean bound = false;
        try {
            if (!trusted(app)) return null;
            if (service == null) {
                if (android.os.Looper.getMainLooper().isCurrentThread()) return null;
                bound = app.bindService(new Intent(BridgeV2.ACTION_BIND).setComponent(TARGET), connection, Context.BIND_AUTO_CREATE);
                if (!bound) return null;
                service = ready.get(3, java.util.concurrent.TimeUnit.SECONDS);
            }
            if (service == null || !trusted(app) || service.getProtocol() != INeronSystemV2.PROTOCOL) return null;
            Result result = call.invoke(service);
            if (bound && keepForConfirmation && result instanceof NeronResult pending
                    && pending.status() == BridgeV2.PENDING_CONFIRMATION) {
                bound = !new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        () -> app.unbindService(connection), 31_000L);
            }
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (RemoteException | RuntimeException | java.util.concurrent.ExecutionException
                 | java.util.concurrent.TimeoutException unavailable) {
            return null;
        } finally {
            if (bound) app.unbindService(connection);
        }
    }

    public Integer snapshot() {
        INeronSystemV2 v2 = remoteV2;
        INeronSystem v1 = remote;
        boolean alive = (v2 != null && v2.asBinder().isBinderAlive())
                || (v1 != null && v1.asBinder().isBinderAlive());
        return alive ? flags : null;
    }

    void refresh() {
        INeronSystemV2 v2 = remoteV2;
        INeronSystem v1 = remote;
        if (v2 == null && v1 == null) return;
        if (reading) { refreshPending = true; return; }
        reading = true;
        io.execute(() -> {
            Integer result = null;
            boolean usedV2 = false;
            try {
                if (v2 != null && v2.asBinder().isBinderAlive()
                        && v2.getProtocol() == INeronSystemV2.PROTOCOL) {
                    result = v2.getStatusFlags();
                    usedV2 = true;
                }
            } catch (RemoteException | RuntimeException ignored) {
                // Fall back to v1 only when v2 is unavailable, never when v2 explicitly denies an operation.
            }
            if (!usedV2) {
                try {
                    if (v1 != null && v1.asBinder().isBinderAlive()
                            && v1.getProtocol() == INeronSystem.PROTOCOL) {
                        result = v1.getStatusFlags();
                    }
                } catch (RemoteException | RuntimeException ignored) {
                    // Includes dead binders and a rejected caller. Never reuse the last permission state.
                }
            }
            Integer current = result;
            boolean v2Used = usedV2;
            App.getApplication().getMainExecutor().execute(() -> {
                reading = false;
                boolean stillConnected = v2Used ? v2 == remoteV2 : v1 == remote;
                if (stillConnected) publish(current);
                if (refreshPending) { refreshPending = false; refresh(); }
            });
        });
    }

    // Native screens can request the service's dialog. No IPC call can authorize a write.
    void askWifi(boolean enable, java.util.function.Consumer<PendingIntent> deliver) {
        Integer state = snapshot();
        if (state == null || !BridgePolicy.canRequestWifi(state)) {
            deliver.accept(null);
            return;
        }
        INeronSystemV2 v2 = remoteV2;
        if (v2 != null && v2.asBinder().isBinderAlive()) {
            String requestId = "wifi-" + UUID.randomUUID();
            pendingV2Request = requestId;
            io.execute(() -> {
                NeronResult response = null;
                try {
                    response = v2.requestOperation(new NeronOperation(requestId,
                            BridgeV2.OP_WIFI, enable));
                } catch (RemoteException | RuntimeException ignored) {}
                NeronResult result = response;
                App.getApplication().getMainExecutor().execute(() -> {
                    // A missing v2 response means that negotiation/binding died. Fall back
                    // to the old typed v1 call; an explicit v2 denial must not be bypassed.
                    if (result == null || v2 != remoteV2) {
                        if (requestId.equals(pendingV2Request)) pendingV2Request = null;
                        askWifiV1(enable, deliver);
                        return;
                    }
                    PendingIntent confirmation = result.confirmation();
                    boolean valid = result.status() == BridgeV2.PENDING_CONFIRMATION
                            && confirmation != null
                            && BridgePolicy.SYSTEM.equals(confirmation.getCreatorPackage());
                    if (!valid) pendingV2Request = null;
                    deliver.accept(valid ? confirmation : null);
                });
            });
            return;
        }
        askWifiV1(enable, deliver);
    }

    void askBluetooth(boolean enable, java.util.function.Consumer<PendingIntent> deliver) {
        Integer state = snapshot();
        INeronSystemV2 service = remoteV2;
        if (state == null || !BridgePolicy.canRequestBluetooth(state)
                || service == null || !service.asBinder().isBinderAlive()) {
            deliver.accept(null);
            return;
        }
        String requestId = "bluetooth-" + UUID.randomUUID();
        io.execute(() -> {
            NeronResult result = null;
            try {
                result = service.requestOperation(new NeronOperation(requestId,
                        BridgeV2.OP_BLUETOOTH, enable));
            } catch (RemoteException | RuntimeException ignored) {}
            NeronResult response = result;
            App.getApplication().getMainExecutor().execute(() -> {
                PendingIntent confirmation = response == null ? null : response.confirmation();
                boolean valid = service == remoteV2 && response != null
                        && response.status() == BridgeV2.PENDING_CONFIRMATION
                        && confirmation != null
                        && BridgePolicy.SYSTEM.equals(confirmation.getCreatorPackage());
                deliver.accept(valid ? confirmation : null);
            });
        });
    }

    void askDisplay(int operation, boolean enable, int value,
                   java.util.function.Consumer<PendingIntent> deliver) {
        INeronSystemV2 service = remoteV2;
        if (service == null || !service.asBinder().isBinderAlive()) {
            deliver.accept(null);
            return;
        }
        String requestId = "display-" + UUID.randomUUID();
        io.execute(() -> {
            NeronResult result = null;
            try { result = service.requestOperation(new NeronOperation(requestId, operation, enable, value)); }
            catch (RemoteException | RuntimeException ignored) {}
            NeronResult response = result;
            App.getApplication().getMainExecutor().execute(() -> {
                PendingIntent confirmation = response == null ? null : response.confirmation();
                boolean valid = service == remoteV2 && response != null
                        && response.status() == BridgeV2.PENDING_CONFIRMATION
                        && confirmation != null
                        && BridgePolicy.SYSTEM.equals(confirmation.getCreatorPackage());
                deliver.accept(valid ? confirmation : null);
            });
        });
    }

    void askDnd(boolean enable, java.util.function.Consumer<PendingIntent> deliver) {
        Integer state = snapshot();
        INeronSystemV2 service = remoteV2;
        if (state == null || !BridgePolicy.canRequestDnd(state)
                || service == null || !service.asBinder().isBinderAlive()) {
            deliver.accept(null);
            return;
        }
        String requestId = "dnd-" + UUID.randomUUID();
        io.execute(() -> {
            NeronResult result = null;
            try { result = service.requestOperation(new NeronOperation(requestId, BridgeV2.OP_DND, enable)); }
            catch (RemoteException | RuntimeException ignored) {}
            NeronResult response = result;
            App.getApplication().getMainExecutor().execute(() -> {
                PendingIntent confirmation = response == null ? null : response.confirmation();
                boolean valid = service == remoteV2 && response != null
                        && response.status() == BridgeV2.PENDING_CONFIRMATION
                        && confirmation != null
                        && BridgePolicy.SYSTEM.equals(confirmation.getCreatorPackage());
                deliver.accept(valid ? confirmation : null);
            });
        });
    }

    void cancelPendingWifi(java.util.function.Consumer<NeronResult> deliver) {
        String requestId = pendingV2Request;
        INeronSystemV2 service = remoteV2;
        if (requestId == null || service == null || !service.asBinder().isBinderAlive()) {
            deliver.accept(null);
            return;
        }
        io.execute(() -> {
            NeronResult result = null;
            try { result = service.cancelOperation(requestId); }
            catch (RemoteException | RuntimeException ignored) {}
            NeronResult current = result;
            App.getApplication().getMainExecutor().execute(() -> {
                if (requestId.equals(pendingV2Request)) pendingV2Request = null;
                deliver.accept(current);
            });
        });
    }

    private void askWifiV1(boolean enable, java.util.function.Consumer<PendingIntent> deliver) {
        pendingV2Request = null;
        INeronSystem service = remote;
        if (service == null || !service.asBinder().isBinderAlive()) {
            deliver.accept(null);
            return;
        }
        io.execute(() -> {
            PendingIntent confirmation = null;
            try {
                confirmation = service.requestWifiConfirmation(enable);
            } catch (RemoteException | RuntimeException ignored) {}
            PendingIntent result = confirmation;
            App.getApplication().getMainExecutor().execute(() -> deliver.accept(service == remote
                    && result != null && BridgePolicy.SYSTEM.equals(result.getCreatorPackage()) ? result : null));
        });
    }
}
