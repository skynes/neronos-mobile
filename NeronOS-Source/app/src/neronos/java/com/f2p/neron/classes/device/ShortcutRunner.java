package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.skynes.neronos.SystemLink;
import net.skynes.neronos.bridge.ShortcutIndex;

public final class ShortcutRunner {
    private static final AtomicBoolean switching = new AtomicBoolean();
    static boolean switchingVpn() { return switching.get(); }
    private static volatile long retryAfter;

    private ShortcutRunner() {}

    public static void local(Activity owner, Executor worker, String id, Consumer<String> reply) {
        Runnable launch = () -> worker.execute(() -> {
            var args = new JsonObject();
            args.addProperty("id", id);
            var result = run(owner, args, () -> !owner.isFinishing() && !owner.isDestroyed());
            String message = switch (result.get("status").getAsString()) {
                case "verified", "already_set" -> id.equals("vpnbox.on") ? "VPN активен." : "VPN выключен.";
                case "busy" -> "VPN уже переключается.";
                case "unavailable" -> "Быстрое действие VPNBOX недоступно.";
                default -> "Состояние VPN не подтверждено. Проверьте VPNBOX.";
            };
            owner.runOnUiThread(() -> { if (!owner.isDestroyed()) reply.accept(message); });
        });
        if (RemoteAccess.level(owner) == RemoteAccess.Level.FULL) launch.run();
        else new android.app.AlertDialog.Builder(owner).setMessage(id.equals("vpnbox.on") ? "Включить VPNBOX?"
                : "Выключить VPNBOX? Раздача может перейти на прямой интернет.")
                .setPositiveButton("Выполнить", (dialog, button) -> launch.run()).setNegativeButton(android.R.string.cancel, null).show();
    }

    static JsonObject run(Context app, JsonObject args, BooleanSupplier allowed) {
        var id = args.get("id");
        if (args.size() != 1 || id == null || !id.isJsonPrimitive() || !id.getAsJsonPrimitive().isString()
                || id.getAsString().length() > 64 || !allowed.getAsBoolean()) return ShortcutCatalog.status("blocked");
        try {
            String token = id.getAsString();
            if (app.getSystemService(KeyguardManager.class).isKeyguardLocked()) return ShortcutCatalog.status("blocked");
            if (!token.equals("vpnbox.on") && !token.equals("vpnbox.off")) {
                boolean started = token.startsWith(ShortcutIndex.BROKER)
                        ? SystemLink.INSTANCE.startShortcut(token, allowed)
                        : ShortcutIndex.start(app.getSystemService(LauncherApps.class), token, false, allowed);
                return ShortcutCatalog.status(started ? "dispatched" : "unavailable");
            }
            if (!ShortcutCatalog.widget(app)) return ShortcutCatalog.status("unavailable");
            if (!switching.compareAndSet(false, true)) return ShortcutCatalog.status("busy");
            try {
                if (NeronVpnService.inUse()) return ShortcutCatalog.status("busy");
                return vpn(app, token.equals("vpnbox.on"), allowed);
            }
            finally { switching.set(false); }
        } catch (RuntimeException unavailable) { return ShortcutCatalog.status("unavailable"); }
    }

    private static boolean singleProvider(Context app) {
        var services = app.getPackageManager().queryIntentServices(new Intent(android.net.VpnService.SERVICE_INTERFACE),
                PackageManager.ResolveInfoFlags.of(0));
        var providers = services.stream().map(service -> service.serviceInfo.packageName)
                .filter(name -> !app.getPackageName().equals(name)).toList();
        return !providers.isEmpty() && providers.stream().allMatch(ShortcutCatalog.VPN::equals);
    }

    private static JsonObject vpn(Context app, boolean enable, BooleanSupplier allowed) {
        var manager = app.getSystemService(ConnectivityManager.class);
        var network = manager.getActiveNetwork();
        var caps = manager.getNetworkCapabilities(network);
        if (caps == null) return ShortcutCatalog.status("unknown");
        boolean active = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        if (active) {
            int owner = caps.getOwnerUid();
            if (owner >= 0 ? !ShortcutCatalog.VPN.equals(app.getPackageManager().getNameForUid(owner)) : !singleProvider(app))
                return ShortcutCatalog.status("ambiguous_provider");
        }
        if (active == enable) return ShortcutCatalog.status("already_set");
        if (SystemClock.elapsedRealtime() < retryAfter) return ShortcutCatalog.status("busy");
        if (!allowed.getAsBoolean() || !network.equals(manager.getActiveNetwork())) return ShortcutCatalog.status("blocked");
        retryAfter = SystemClock.elapsedRealtime() + 30000;
        app.sendBroadcast(new Intent("ms.f2p.vbox.action.TOGGLE_VPN").setComponent(ShortcutCatalog.WIDGET));
        for (int attempt = 0; attempt < 24; attempt++) {
            try { Thread.sleep(250); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
            if (Boolean.valueOf(enable).equals(ShortcutCatalog.vpn(app))) {
                retryAfter = 0;
                return ShortcutCatalog.status("verified");
            }
        }
        return ShortcutCatalog.status("unverified");
    }
}
