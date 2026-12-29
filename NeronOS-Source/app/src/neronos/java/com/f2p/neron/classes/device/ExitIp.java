package com.f2p.neron.classes.device;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;

final class ExitIp {
    static final String TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace";
    private static final AtomicBoolean checking = new AtomicBoolean();
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    private static JsonObject result(String status) {
        var reply = new JsonObject();
        reply.addProperty("status", status);
        return reply;
    }

    static JsonObject parse(String trace, String route) throws IOException {
        String ip = null;
        String country = null;
        for (String line : trace.split("\\r?\\n")) {
            if (line.startsWith("ip=")) {
                if (ip != null) throw new IOException();
                ip = line.substring(3);
            } else if (line.startsWith("loc=")) {
                if (country != null) throw new IOException();
                country = line.substring(4);
            }
        }
        if (ip == null || country == null || !COUNTRIES.contains(country)
                || !(ip.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}") || ip.contains(":") && ip.matches("[a-fA-F0-9:]{2,39}"))) throw new IOException();
        var address = InetAddress.getByName(ip);
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) throw new IOException();
        var reply = result("done");
        reply.addProperty("ip", ip);
        reply.addProperty("country_code", country);
        reply.addProperty("country", new Locale("", country).getDisplayCountry(Locale.ENGLISH));
        reply.addProperty("route", route);
        return reply;
    }

    static JsonObject check(Context app, JsonObject args, BooleanSupplier allowed) {
        var field = args.get("route");
        if (args.size() != 1 || field == null || !field.isJsonPrimitive() || !Set.of("auto", "xray").contains(field.getAsString())) return result("invalid_input");
        if (!checking.compareAndSet(false, true)) return result("busy");
        try {
            if (!allowed.getAsBoolean()) return result("blocked");
            var live = NeronVpnService.running();
            JsonObject reply;
            if (live != null) {
                var rust = NeronVpnService.activeRust();
                if (rust == null) return result("network_unavailable");
                reply = parse(rust.trace(), "xray");
                if (live != NeronVpnService.running()) return result("network_unavailable");
            } else {
                if (field.getAsString().equals("xray")) return result("not_running");
                if (NeronVpnService.inUse() || ShortcutRunner.switchingVpn()) return result("busy");
                var manager = app.getSystemService(ConnectivityManager.class);
                var network = manager.getActiveNetwork();
                var caps = manager.getNetworkCapabilities(network);
                if (network == null || caps == null) return result("network_unavailable");
                var request = (HttpsURLConnection) network.openConnection(new URL(TRACE_URL));
                try {
                    request.setInstanceFollowRedirects(false);
                    request.setUseCaches(false);
                    request.setConnectTimeout(5000);
                    request.setReadTimeout(5000);
                    if (request.getResponseCode() != 200) return result("network_unavailable");
                    try (var stream = request.getInputStream()) {
                        byte[] data = stream.readNBytes(4097);
                        if (data.length > 4096 || NeronVpnService.inUse() || !network.equals(manager.getActiveNetwork())) return result("network_unavailable");
                        reply = parse(new String(data, StandardCharsets.UTF_8), caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "android_vpn" : "default");
                    }
                } finally { request.disconnect(); }
            }
            return allowed.getAsBoolean() ? reply : result("blocked");
        } catch (IOException | RuntimeException | LinkageError unavailable) { return result("network_unavailable"); }
        finally { checking.set(false); }
    }
}
