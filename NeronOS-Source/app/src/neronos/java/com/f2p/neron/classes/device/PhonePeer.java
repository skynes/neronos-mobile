package com.f2p.neron.classes.device;

import android.content.Context;
import android.util.Base64;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.net.InetAddress;
import java.lang.reflect.Proxy;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Executors;

final class PhonePeer {
    private static final java.util.concurrent.ExecutorService NETWORK = Executors.newSingleThreadExecutor();
    private static final ScheduledExecutorService MEDIA_LEASES = Executors.newSingleThreadScheduledExecutor();
    private static final long MEDIA_LEASE_SECONDS = 120;
    private volatile String generation = UUID.randomUUID().toString();
    private boolean appActions;
    private volatile boolean stopped;
    private boolean starting;
    private Object client, server;
    private JsonObject endpoint;
    private Object mediaServer;
    private ScheduledFuture<?> mediaLease;
    private long leaseRevision;
    private String mediaUrl, mediaAddress, mediaTicket, mediaSession, mediaGrant, mediaBinding;
    private Runnable dismissVideo;

    String revision(Context context) {
        boolean available = PhoneGateway.appActionsAvailable(context);
        synchronized (this) {
            if (appActions != available) {
                generation = UUID.randomUUID().toString();
                appActions = available;
            }
            return generation + "." + RemoteAccess.level(context).name() + (endpoint == null ? "" : ".peer");
        }
    }

    synchronized void rotate() {
        generation = UUID.randomUUID().toString();
        closeMedia();
    }

    synchronized void stop() {
        stopped = true;
        var prior = client;
        var listener = server;
        closeMedia();
        endpoint = null;
        client = server = null;
        if (prior != null) NETWORK.execute(() -> close(prior, listener));
    }

    private static void close(Object peer, Object listener) {
        try { if (listener != null) listener.getClass().getMethod("close").invoke(listener); }
        catch (Exception ignored) {}
        try { if (peer != null) peer.getClass().getMethod("stop", long.class).invoke(peer, 10L); }
        catch (Exception ignored) {}
    }

    void sync(PhoneGateway rpc, String binding, JsonObject input, JsonObject output) {
        String before = generation;
        String grant = rpc.testMediaGrant();
        synchronized (this) {
            if (stopped || !before.equals(generation)) return;
            syncLocked(rpc, binding, grant, input, output);
        }
    }

    private void syncLocked(PhoneGateway rpc, String binding, String grant, JsonObject input, JsonObject output) {
        if (endpoint != null) {
            output.add("endpoint", endpoint.deepCopy());
            syncMedia(grant, binding, input, output);
            if (mediaSession != null && output.has("testMedia")) {
                dismissVideo = DesktopVideoActivity.offer(rpc.app, mediaSession, MEDIA_LEASE_SECONDS);
            }
        }
        if (endpoint != null || starting || !input.has("setupKey")) return;
        String management = input.get("management").getAsString();
        if (!"https://net.neron.one".equals(management)) return;
        String setupKey = input.get("setupKey").getAsString();
        String name = input.get("name").getAsString();
        if (!name.matches("nos-[0-9a-f]{24}") || setupKey.isBlank()) return;
        starting = true;
        NETWORK.execute(() -> connect(rpc, binding, management, name, setupKey));
    }

    synchronized void syncMedia(String grant, String binding, JsonObject input, JsonObject output) {
        if (mediaServer != null && (!mediaGrant.equals(grant) || !mediaBinding.equals(binding))) closeMedia();
        if (stopped || grant == null) return;
        if (!input.has("testMedia") || !input.get("testMedia").isJsonObject()) return;
        var request = input.getAsJsonObject("testMedia");
        String action = request.has("action") ? request.get("action").getAsString() : "";
        if (action.equals("stop")) {
            if (mediaSession != null && request.has("session") && mediaSession.equals(request.get("session").getAsString())) {
                closeMedia();
                var stopped = new JsonObject();
                stopped.addProperty("state", "stopped");
                output.add("testMedia", stopped);
            }
            return;
        }
        if (action.equals("keepalive")) {
            if (mediaUrl != null && request.has("session") && mediaSession.equals(request.get("session").getAsString())
                    && binding.equals(mediaBinding) && grant.equals(mediaGrant)) {
                renewMediaLease(mediaSession);
                addMedia(output);
            }
            return;
        }
        if (!action.equals("start") || !request.has("address") || !request.has("ticket")) return;
        String address = request.get("address").getAsString();
        String ticket = request.get("ticket").getAsString();
        if (!validMediaAddress(address) || !validMediaTicket(ticket)) return;
        if (mediaServer != null && address.equals(mediaAddress) && ticket.equals(mediaTicket)
                && binding.equals(mediaBinding) && grant.equals(mediaGrant)) {
            renewMediaLease(mediaSession);
            addMedia(output);
            return;
        }
        closeMedia();
        try {
            mediaServer = client.getClass().getMethod("serveMedia", String.class, String.class).invoke(client, address, ticket);
            mediaUrl = (String) mediaServer.getClass().getMethod("address").invoke(mediaServer);
            mediaAddress = address;
            mediaTicket = ticket;
            mediaSession = UUID.randomUUID().toString();
            mediaGrant = grant;
            mediaBinding = binding;
            renewMediaLease(mediaSession);
            addMedia(output);
        } catch (Exception | LinkageError unavailable) {
            closeMedia();
        }
    }

    private void addMedia(JsonObject output) {
        var media = new JsonObject();
        media.addProperty("state", "active");
        media.addProperty("session", mediaSession);
        output.add("testMedia", media);
    }

    synchronized String videoUrl(String session, String grant, String binding) {
        return mediaSession != null && mediaSession.equals(session) && mediaGrant.equals(grant)
                && mediaBinding.equals(binding) ? mediaUrl : null;
    }

    private synchronized void renewMediaLease(String session) {
        if (mediaLease != null) mediaLease.cancel(false);
        long revision = ++leaseRevision;
        mediaLease = MEDIA_LEASES.schedule(() -> {
            synchronized (PhonePeer.this) {
                if (revision == leaseRevision && session.equals(mediaSession)) closeMedia();
            }
        }, MEDIA_LEASE_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
    }

    synchronized void closeMedia() {
        leaseRevision++;
        if (mediaLease != null) mediaLease.cancel(false);
        mediaLease = null;
        Object prior = mediaServer;
        mediaServer = null;
        mediaUrl = mediaAddress = mediaTicket = mediaSession = mediaGrant = mediaBinding = null;
        if (dismissVideo != null) dismissVideo.run();
        dismissVideo = null;
        try { if (prior != null) prior.getClass().getMethod("close").invoke(prior); }
        catch (Exception ignored) {}
    }

    static boolean validMediaAddress(String address) {
        if (address == null || !address.matches("100\\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})\\.(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2}):47918")) return false;
        try { return InetAddress.getByName(address.substring(0, address.lastIndexOf(':'))).getAddress().length == 4; }
        catch (Exception invalid) { return false; }
    }

    static boolean validMediaTicket(String ticket) {
        return ticket != null && ticket.matches("[A-Za-z0-9_-]{43}");
    }

    private void connect(PhoneGateway rpc, String binding, String management, String name, String setupKey) {
        Object peer = null, listener = null;
        try {
            if (stopped) return;
            String pkg = "one.neron.android.netbird.netbirdandroid.";
            Class<?> bridge = Class.forName(pkg + "Netbirdandroid");
            Class<?> handler = Class.forName(pkg + "MCPHandler");
            File dir = new File(rpc.app.getNoBackupFilesDir(), "os-peer-" + binding);
            if (!dir.isDirectory() && !dir.mkdir()) return;
            peer = bridge.getMethod("new_", String.class, String.class, String.class, String.class)
                    .invoke(null, name, management, setupKey, dir.getAbsolutePath());
            peer.getClass().getMethod("start", long.class).invoke(peer, 45L);
            if (stopped) return;
            var status = JsonParser.parseString((String) peer.getClass().getMethod("status").invoke(peer)).getAsJsonObject();
            if (!"connected".equals(status.get("state").getAsString())) return;
            var secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            String token = Base64.encodeToString(secret, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            Object callback = Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[]{handler},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "respond" -> stopped ? "" : rpc.respond((String) args[0]);
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> "NeronOS MCP";
                    });
            listener = peer.getClass().getMethod("serveMCP", String.class, handler).invoke(peer, token, callback);
            var info = new JsonObject();
            info.addProperty("ip", status.get("netbirdIp").getAsString().split("/")[0]);
            info.addProperty("pin", (String) listener.getClass().getMethod("pin").invoke(listener));
            info.addProperty("token", token);
            synchronized (this) {
                if (stopped) return;
                client = peer;
                server = listener;
                endpoint = info;
                rotate();
                peer = listener = null;
            }
        } catch (Exception | LinkageError unavailable) {
            return;
        } finally {
            close(peer, listener);
            synchronized (this) { starting = false; }
        }
    }
}
