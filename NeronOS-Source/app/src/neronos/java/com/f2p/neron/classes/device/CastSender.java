package com.f2p.neron.classes.device;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

final class CastSender {
    record Device(String protocol, String name, InetSocketAddress address, Dlna.Target target) {}
    private record Ticket(Device device, Network network, String scope, String grant, long expires) {}
    private static final Map<String, Ticket> tickets = new HashMap<>();
    private static final AtomicBoolean scanning = new AtomicBoolean();

    static Device resolveTicket(String id, String scope, String grant, Network network) {
        synchronized (tickets) {
            Ticket ticket = tickets.get(id);
            if (ticket == null || !ticket.scope.equals(scope) || !ticket.grant.equals(grant)
                    || !ticket.network.equals(network) || ticket.expires <= SystemClock.elapsedRealtime()) return null;
            return ticket.device;
        }
    }
    private static final Set<String> types = Set.of("video/mp4", "audio/mpeg", "audio/mp4", "application/vnd.apple.mpegurl");

    static boolean validMedia(String url, String mime) {
        if (url.length() > 2048 || !types.contains(mime)) return false;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return "https".equals(uri.getScheme()) && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && uri.getRawQuery() == null && uri.getPort() == -1 && host != null && host.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,}")
                    && !host.toLowerCase(java.util.Locale.ROOT).endsWith(".local") && !uri.getPath().isEmpty()
                    && url.equals(uri.toASCIIString());
        } catch (IllegalArgumentException malformed) { return false; }
    }

    private static JsonObject status(String state) {
        var result = new JsonObject();
        result.addProperty("status", state);
        return result;
    }

    static JsonObject call(Context app, String scope, String grant, JsonObject args, BooleanSupplier active) {
        var manager = app.getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        var caps = manager.getNetworkCapabilities(network);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return status("wifi_required");
        BooleanSupplier allowed = () -> active.getAsBoolean() && network.equals(manager.getActiveNetwork());
        if (!allowed.getAsBoolean()) return status("blocked");
        try {
            if (args.size() == 0) {
                if (!scanning.compareAndSet(false, true)) return status("busy");
                try (var scan = new Scan(app.getSystemService(NsdManager.class), network)) {
                    scan.start("chromecast", "_googlecast._tcp");
                    scan.start("airplay", "_airplay._tcp");
                    long deadline = System.nanoTime() + 3_200_000_000L;
                    var renderers = new HashMap<String, Device>();
                    try {
                        Dlna.discover(network, manager.getLinkProperties(network), renderers, allowed, deadline);
                    } catch (IOException | RuntimeException failed) { scan.incomplete = true; }
                    synchronized (scan) { scan.devices.putAll(renderers); }
                    Thread.sleep(Math.max(0, (deadline - System.nanoTime()) / 1_000_000));
                    if (!allowed.getAsBoolean()) return status("blocked");
                    return scan.results(scope, grant);
                } finally { scanning.set(false); }
            }
            for (String key : Set.of("receiver_id", "url", "mime")) {
                if (!args.has(key) || !args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isString()) return status("blocked");
            }
            String url = args.get("url").getAsString(), mime = args.get("mime").getAsString();
            if (!validMedia(url, mime)) return status("invalid_media");
            Device device = resolveTicket(args.get("receiver_id").getAsString(), scope, grant, network);
            if (device == null) return status("rediscover");
            if (device.target != null) return status(Dlna.play(network.getSocketFactory(), device, url, mime, allowed));
            boolean airplay = device.protocol.equals("airplay");
            if (airplay && mime.startsWith("audio/")) return status("unsupported");
            try (var socket = network.getSocketFactory().createSocket()) {
                var deadline = new java.util.Timer(true);
                try {
                    deadline.schedule(new java.util.TimerTask() {
                        public void run() { try { socket.close(); } catch (IOException ignored) {} }
                    }, 12000);
                    socket.connect(device.address, 2000);
                    socket.setSoTimeout(4000);
                    String result = airplay ? CastProtocol.airplay(socket, url, allowed) : CastProtocol.google(socket, url, mime, allowed);
                    return status(allowed.getAsBoolean() ? result : "blocked");
                } finally { deadline.cancel(); }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return status("cancelled");
        } catch (IOException | java.security.GeneralSecurityException | RuntimeException failure) {
            return status("unavailable");
        }
    }

    static final class Scan implements AutoCloseable {
        final NsdManager nsd;
        final Network network;
        final Map<String, Device> devices = new HashMap<>();
        final ArrayList<NsdManager.DiscoveryListener> searches = new ArrayList<>();
        final Map<String, NsdManager.ServiceInfoCallback> callbacks = new HashMap<>();
        boolean closed;
        volatile boolean incomplete;

        Scan(NsdManager nsd, Network network) { this.nsd = nsd; this.network = network; }

        void start(String protocol, String type) {
            var listener = new NsdManager.DiscoveryListener() {
                public void onDiscoveryStarted(String type) {}
                public void onDiscoveryStopped(String type) {}
                public void onStartDiscoveryFailed(String type, int error) { incomplete = true; }
                public void onStopDiscoveryFailed(String type, int error) { incomplete = true; }
                public void onServiceFound(NsdServiceInfo info) { resolve(protocol, info); }
                public void onServiceLost(NsdServiceInfo info) {
                    synchronized (Scan.this) { devices.remove(protocol + info.getServiceName()); }
                }
            };
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, network, Runnable::run, listener);
            searches.add(listener);
        }

        synchronized void resolve(String protocol, NsdServiceInfo info) {
            String key = protocol + info.getServiceName();
            if (closed || callbacks.containsKey(key)) return;
            if (callbacks.size() >= 16) { incomplete = true; return; }
            var callback = new NsdManager.ServiceInfoCallback() {
                public void onServiceInfoCallbackRegistrationFailed(int error) { incomplete = true; }
                public void onServiceInfoCallbackUnregistered() {}
                public void onServiceLost() { synchronized (Scan.this) { devices.remove(key); } }
                public void onServiceUpdated(NsdServiceInfo found) {
                    synchronized (Scan.this) {
                        if (closed || !network.equals(found.getNetwork())) return;
                        int port = found.getPort();
                        boolean validPort = switch (protocol) {
                            case "androidtv" -> port == 6466;
                            case "chromecast" -> port == 8009;
                            case "airplay" -> port == 7000 || port == 5000;
                            default -> false;
                        };
                        if (!validPort) return;
                        byte[] friendly = found.getAttributes().get("fn");
                        String label = friendly == null ? found.getServiceName() : new String(friendly, StandardCharsets.UTF_8);
                        String name = label.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "").trim();
                        for (var address : found.getHostAddresses()) {
                            if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                                devices.put(key, new Device(protocol, name.substring(0, Math.min(64, name.length())), new InetSocketAddress(address, port), null));
                                break;
                            }
                        }
                    }
                }
            };
            try {
                nsd.registerServiceInfoCallback(info, Runnable::run, callback);
                callbacks.put(key, callback);
            } catch (RuntimeException failed) { incomplete = true; }
        }

        synchronized JsonObject results(String scope, String grant) {
            var list = new JsonArray();
            synchronized (tickets) {
                long now = SystemClock.elapsedRealtime();
                tickets.values().removeIf(ticket -> ticket.expires <= now || ticket.scope.equals(scope));
                for (Device device : devices.values()) {
                    if (tickets.size() >= 64) { incomplete = true; break; }
                    String id = UUID.randomUUID().toString();
                    tickets.put(id, new Ticket(device, network, scope, grant, now + 120000));
                    var item = new JsonObject();
                    item.addProperty("receiver_id", id);
                    item.addProperty("protocol", device.protocol);
                    item.addProperty("name", device.name);
                    list.add(item);
                }
            }
            var result = status("reported");
            result.add("devices", list);
            result.addProperty("partial", incomplete);
            return result;
        }

        public void close() {
            synchronized (this) { closed = true; }
            for (var search : searches) {
                try { nsd.stopServiceDiscovery(search); } catch (RuntimeException ignored) {}
            }
            for (var callback : callbacks.values()) {
                try { nsd.unregisterServiceInfoCallback(callback); } catch (RuntimeException ignored) {}
            }
        }
    }
}
