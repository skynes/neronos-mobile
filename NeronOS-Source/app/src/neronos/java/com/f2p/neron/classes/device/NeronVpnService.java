package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

public final class NeronVpnService extends VpnService {
    private static final String CHANNEL = "neron_vpn";
    private static final int NOTICE = 27140;
    private static final int APPROVAL = 27141;
    private static final int FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
    private static final java.util.concurrent.ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static volatile String state = "stopped";
    private static Request pending;
    private static volatile NeronVpnService current;
    private ParcelFileDescriptor tunnel;
    private volatile RustTunnel rust;
    private volatile Live live;
    record Live(String strategy, java.util.List<VpnPool.Node> nodes, boolean pinned) {
        int[] slots() { return nodes.stream().mapToInt(VpnPool.Node::index).toArray(); }
    }

    private record Request(String config, Live live, BooleanSupplier allowed, long expires) {
        boolean valid() { return SystemClock.elapsedRealtime() < expires && allowed.getAsBoolean(); }
    }

    static boolean available() {
        return android.os.Build.SUPPORTED_ABIS.length > 0
                && android.os.Build.SUPPORTED_ABIS[0].equals("arm64-v8a");
    }

    private static JsonObject result(String value) {
        var response = new JsonObject();
        response.addProperty("status", value);
        return response;
    }

    public static JsonObject status() {
        if (!available()) return result("engine_unavailable");
        var response = result(state);
        var service = current;
        if (service != null && state.equals("running")) {
            response.addProperty("engine", "rust");
            var snapshot = service.live;
            response.addProperty("strategy", snapshot.strategy());
            response.addProperty("node_count", snapshot.nodes().size());
            response.addProperty("pinned_routes", snapshot.pinned());
            int[] delays = new int[snapshot.nodes().size()];
            if (!snapshot.strategy().equals("best") && service.rust.observe(delays) && service.live == snapshot) {
                response.add("observations", VpnPool.observations(snapshot.slots(), delays));
            } else if (snapshot.strategy().equals("best")) response.addProperty("index", snapshot.slots()[0]);
        }
        return response;
    }

    public static synchronized boolean inUse() {
        return current != null || pending != null || state.equals("stopping");
    }

    private static Notification.Builder notice(Context app) {
        var manager = app.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Neron VPN", NotificationManager.IMPORTANCE_DEFAULT));
        return new Notification.Builder(app, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Neron VPN · Xray").setVisibility(Notification.VISIBILITY_PRIVATE);
    }

    public static final class Consent extends Activity {
        @Override protected void onCreate(Bundle saved) {
            super.onCreate(saved);
            if (saved != null) return;
            if (RemoteAccess.level(this) != RemoteAccess.Level.FULL || !Boolean.FALSE.equals(ShortcutCatalog.vpn(this))) {
                finish();
                return;
            }
            Intent prompt = VpnService.prepare(this);
            if (prompt == null) finish();
            else startActivityForResult(prompt, 1);
        }

        @Override protected void onActivityResult(int code, int result, Intent data) {
            super.onActivityResult(code, result, data);
            finish();
        }
    }

    static synchronized RustTunnel activeRust() {
        return running() == null ? null : current.rust;
    }

    static synchronized Live running() {
        return current != null && state.equals("running") ? current.live : null;
    }

    static synchronized boolean replace(Live expected, Live next, BooleanSupplier allowed) {
        if (running() != expected || expected.pinned() || !allowed.getAsBoolean()) return false;
        String config = VlessProfile.config(next.nodes().stream().map(VpnPool.Node::outbound).toList(), next.strategy());
        if (!current.rust.replace(config)) return false;
        current.live = next;
        return true;
    }

    static synchronized JsonObject connect(Context app, String config, String strategy, java.util.List<VpnPool.Node> nodes, BooleanSupplier allowed) {
        if (!available() || !allowed.getAsBoolean()) return result("blocked");
        if (inUse() || ShortcutRunner.switchingVpn()) return result("busy");
        Boolean vpn = ShortcutCatalog.vpn(app);
        if (vpn == null || vpn) return result(vpn == null ? "network_unavailable" : "other_vpn_active");
        var notifications = app.getSystemService(NotificationManager.class);
        if (prepare(app) != null) {
            var tap = PendingIntent.getActivity(app, APPROVAL, new Intent(app, Consent.class), FLAGS);
            notifications.notify(APPROVAL, notice(app).setContentText("Разрешите VPN, затем повторите подключение")
                    .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(120000).build());
            return result("consent_required");
        }
        notifications.cancel(APPROVAL);
        var live = new Live(strategy, java.util.List.copyOf(nodes), config.contains("\"outboundTag\":\"node-"));
        pending = new Request(config, live, allowed, SystemClock.elapsedRealtime() + 15000);
        state = "starting";
        try { app.startForegroundService(new Intent(app, NeronVpnService.class).setAction("connect")); }
        catch (RuntimeException unavailable) { pending = null; state = "start_failed"; }
        return status();
    }

    static synchronized JsonObject disconnect(Context app) {
        app.getSystemService(NotificationManager.class).cancel(APPROVAL);
        pending = null;
        if (current != null) {
            current.shutdown();
        } else if (!state.equals("stopping")) state = "stopped";
        return status();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        synchronized (NeronVpnService.class) {
            if (intent != null && "stop".equals(intent.getAction())) {
                disconnect(this);
                stopSelf();
                return START_NOT_STICKY;
            }
            if (current == this) return START_NOT_STICKY;
            Request request = pending;
            pending = null;
            if (request == null || intent == null || !"connect".equals(intent.getAction())) {
                stopSelf();
                return START_NOT_STICKY;
            }
            current = this;
            var stop = PendingIntent.getService(this, NOTICE, new Intent(this, NeronVpnService.class).setAction("stop"), FLAGS);
            startForeground(NOTICE, notice(this).setOngoing(true).setContentText("VPN для приложений телефона")
                    .addAction(new Notification.Action.Builder(null, "Отключить", stop).build()).build());
            WORKER.execute(() -> startTunnel(request));
        }
        return START_NOT_STICKY;
    }

    private void startTunnel(Request request) {
        try {
            if (current != this || !state.equals("starting") || !request.valid()
                    || !Boolean.FALSE.equals(ShortcutCatalog.vpn(this)) || prepare(this) != null) return;
            tunnel = new Builder().setSession("Neron Xray").setMtu(VlessProfile.MTU)
                    .addAddress("10.77.0.2", 32).addAddress("fd77:6e65:726f::2", 128)
                    .addRoute("0.0.0.0", 0).addRoute("::", 0).addDnsServer("1.1.1.1").addDnsServer("9.9.9.9")
                    .addDisallowedApplication(getPackageName()).establish();
            if (tunnel == null) return;
            rust = new RustTunnel(this, tunnel.getFd(), request.config());
            live = request.live();
            synchronized (NeronVpnService.class) {
                if (current == this && state.equals("starting") && request.valid()) state = "running";
            }
        } catch (Exception | LinkageError failed) {
            return;
        } finally {
            synchronized (NeronVpnService.class) {
                if (current == this && state.equals("starting")) {
                    state = "start_failed";
                    shutdown();
                }
            }
        }
    }

    @Override public void onRevoke() { shutdown(); }

    void shutdown() {
        synchronized (NeronVpnService.class) {
            if (current == this) {
                current = null;
                stopSelf();
                boolean failed = state.equals("start_failed");
                state = "stopping";
                WORKER.execute(() -> {
                    try {
                        if (rust != null) rust.close();
                    } finally {
                        if (tunnel != null) try { tunnel.close(); } catch (java.io.IOException ignored) {}
                        state = failed ? "start_failed" : "stopped";
                    }
                });
            }
        }
    }

    @Override public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
