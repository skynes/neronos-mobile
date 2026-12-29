package com.f2p.neron.classes.device;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Locale;
import net.skynes.neronos.SystemLink;
import net.skynes.neronos.bridge.ShortcutIndex;

final class ShortcutCatalog {
    static final String VPN = "ms.f2p.vbox";
    static final ComponentName WIDGET = new ComponentName(VPN, VPN + ".VpnWidgetProvider");
    private static final String SIGNER = "9d2e38ffd61e06f3182560dc052e54d908d4dd7cd1901abe63bd226b6a8d62e0";
    static boolean widget(Context context) {
        try {
            var packages = context.getPackageManager();
            var receiver = packages.getReceiverInfo(WIDGET, PackageManager.ComponentInfoFlags.of(0));
            return receiver.exported && receiver.enabled && receiver.applicationInfo.enabled
                    && packages.hasSigningCertificate(VPN, java.util.HexFormat.of().parseHex(SIGNER), PackageManager.CERT_INPUT_SHA256);
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) { return false; }
    }

    static Boolean vpn(Context context) {
        var manager = context.getSystemService(ConnectivityManager.class);
        var caps = manager.getNetworkCapabilities(manager.getActiveNetwork());
        return caps == null ? null : caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private static JsonObject entry(String id, String app, String label, String source) {
        var item = new JsonObject();
        item.addProperty("id", id);
        item.addProperty("package", app);
        item.addProperty("label", label);
        item.addProperty("source", source);
        return item;
    }

    static JsonObject status(String value) {
        var result = new JsonObject();
        result.addProperty("status", value);
        return result;
    }

    static JsonObject list(Context context, JsonObject args) {
        var query = args.get("query");
        var offset = args.get("offset");
        if (args.size() != 2 || query == null || !query.isJsonPrimitive() || !query.getAsJsonPrimitive().isString()
                || query.getAsString().length() > 80 || offset == null || !offset.toString().matches("0|[1-9][0-9]{0,4}|100000")) return status("blocked");
        String filter = query.getAsString().strip().toLowerCase(Locale.ROOT);
        var page = new JsonArray();
        int start = offset.getAsInt();
        if (widget(context)) {
            for (boolean enable : new boolean[]{true, false}) {
                String id = enable ? "vpnbox.on" : "vpnbox.off";
                String label = enable ? "Включить VPNBOX" : "Выключить VPNBOX";
                if (!(VPN + " " + label + " " + id).toLowerCase(Locale.ROOT).contains(filter)) continue;
                if (start > 0) start--;
                else page.add(entry(id, VPN, label, "widget"));
            }
        }
        String[] rows = SystemLink.INSTANCE.readShortcuts(query.getAsString(), start);
        boolean broker = rows != null;
        if (!broker) {
            try { rows = ShortcutIndex.list(context.getSystemService(LauncherApps.class), query.getAsString(), start, false); }
            catch (SecurityException denied) { rows = null; }
        }
        var result = status("reported");
        result.addProperty("android_access", rows != null);
        result.addProperty("system_broker", broker);
        result.addProperty("vpn_active", vpn(context));
        for (int index = 0; rows != null && index + 2 < rows.length; index += 3) {
            if (page.size() == ShortcutIndex.PAGE) {
                result.addProperty("next_offset", offset.getAsInt() + page.size());
                break;
            }
            page.add(entry(rows[index], rows[index + 1], rows[index + 2], "android"));
        }
        result.add("items", page);
        return result;
    }
}
