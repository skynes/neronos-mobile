package com.f2p.neron.classes.device;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

public final class VpnBoxSource {
    private static final String FREE = "vpnbox-free-v1";
    private static volatile Session session;
    private static volatile long generation;
    private record Session(String grant, String key) {}
    record Batch(String status, JsonArray links) {}

    public static synchronized void clear() { generation++; session = null; VpnBoxTools.clear(); }

    public static synchronized boolean attach(Context app, String key) {
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null || app.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()
                || !key.matches("[A-Za-z0-9_-]{1,256}")) return false;
        generation++;
        session = new Session(grant, key);
        return true;
    }

    static JsonArray select(JsonArray servers, List<VpnPool.Node> active) {
        var seen = new java.util.HashSet<java.util.Map<String, Object>>();
        for (var node : active) seen.add(node.outbound());
        var options = new java.util.ArrayList<String>();
        for (var item : servers) {
            if (!item.isJsonObject()) continue;
            var server = item.getAsJsonObject();
            if (server.has("locked") && !java.util.Set.of("false", "0").contains(server.get("locked").toString())) continue;
            if (!server.has("link") || !server.get("link").isJsonPrimitive()) continue;
            String link = server.get("link").getAsString();
            try {
                if (seen.add(VlessProfile.outbound(link))) options.add(link);
            } catch (IllegalArgumentException invalid) { }
        }
        Collections.shuffle(options);
        var links = new JsonArray();
        options.stream().limit(8).forEach(links::add);
        return links;
    }

    private static AtomicFile account(Context app) {
        return new AtomicFile(new java.io.File(app.getNoBackupFilesDir(), FREE));
    }

    public static synchronized void forget(Context app) {
        clear();
        account(app).delete();
    }

    static HttpsURLConnection open(String path) throws IOException {
        return open(path, false);
    }

    static HttpsURLConnection open(String path, boolean ping) throws IOException {
        var request = (HttpsURLConnection) new URL((ping ? "https://ping.f2p.ms/" : "https://vpnbox.f2p.ms/") + path).openConnection();
        request.setInstanceFollowRedirects(false);
        request.setUseCaches(false);
        request.setConnectTimeout(5000);
        request.setReadTimeout(8000);
        request.setRequestProperty("Accept", "application/json");
        request.setRequestProperty("x-vpnbox-client", "mcp");
        return request;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean opening = new java.util.concurrent.atomic.AtomicBoolean();

    static String key(String grant) {
        var source = session;
        return source != null && source.grant().equals(grant) ? source.key() : null;
    }

    static Batch free(Context app, String grant, BooleanSupplier allowed) {
        var state = ensure(app, grant, allowed, true);
        return state.status().equals("done") ? fetch(grant, List.of()) : state;
    }

    static Batch ensure(Context app, String grant, BooleanSupplier allowed, boolean register) {
        if (!opening.compareAndSet(false, true)) return new Batch("busy", new JsonArray());
        long expected = generation;
        var file = account(app);
        try {
            if (!allowed.getAsBoolean()) return new Batch("blocked", new JsonArray());
            if (key(grant) != null) return new Batch("done", new JsonArray());
            String key;
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            if (file.getBaseFile().exists()) {
                var store = java.security.KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                byte[] data = file.readFully();
                cipher.init(Cipher.DECRYPT_MODE, store.getKey(FREE, null), new GCMParameterSpec(128, data, 0, 12));
                key = new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
            } else {
                if (!register) return new Batch("not_linked", new JsonArray());
                var generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(FREE, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
                cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey());
                var request = open("api/v1/mcp/register");
                try {
                    request.setRequestMethod("POST");
                    request.setRequestProperty("Content-Type", "application/json");
                    request.setDoOutput(true);
                    byte[] body = "{\"language\":\"ru\",\"client_id\":\"NeronOS\"}".getBytes(StandardCharsets.UTF_8);
                    request.setFixedLengthStreamingMode(body.length);
                    try (var out = request.getOutputStream()) { out.write(body); }
                    int code = request.getResponseCode();
                    if (code == 429) return new Batch("registration_rate_limited", new JsonArray());
                    if (code != 201 && code != 200) throw new IOException();
                    try (var stream = request.getInputStream()) {
                        byte[] data = stream.readNBytes(16385);
                        if (data.length > 16384) throw new IOException();
                        key = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject().get("key").getAsString();
                    }
                } finally { request.disconnect(); }
                if (!key.matches("[A-Za-z0-9_-]{1,256}")) throw new IOException();
                synchronized (VpnBoxSource.class) {
                    if (generation != expected) return new Batch("blocked", new JsonArray());
                    var out = file.startWrite();
                    try {
                        out.write(cipher.getIV());
                        out.write(cipher.doFinal(key.getBytes(StandardCharsets.UTF_8)));
                        file.finishWrite(out);
                    } catch (Exception failure) { file.failWrite(out); throw failure; }
                }
            }
            if (!allowed.getAsBoolean() || generation != expected) return new Batch("blocked", new JsonArray());
            var source = new Session(grant, key);
            synchronized (VpnBoxSource.class) {
                if (generation != expected) return new Batch("blocked", new JsonArray());
                session = source;
            }
            return new Batch("done", new JsonArray());
        } catch (Exception unavailable) { return new Batch("source_unavailable", new JsonArray()); }
        finally { opening.set(false); }
    }

    static Batch fetch(String grant, List<VpnPool.Node> active) {
        var source = session;
        if (source == null || !grant.equals(source.grant())) return new Batch("not_linked", new JsonArray());
        var batch = requestServers(source, active);
        return source == session ? batch : new Batch("not_linked", new JsonArray());
    }

    private static Batch requestServers(Session source, List<VpnPool.Node> active) {
        HttpsURLConnection request = null;
        try {
            request = open(source.key() + ".json");
            request.setRequestProperty("Authorization", "Bearer " + source.key());
            request.setRequestProperty("x-vpnbox-user-key", source.key());
            request.setRequestProperty("x-vpnbox-mcp-action", "find_servers");
            request.setRequestProperty("x-vpnbox-mcp-protocols", "vless");
            request.setRequestProperty("x-vpnbox-mcp-include-locked", "false");
            request.setRequestProperty("x-vpnbox-mcp-limit", "50");
            if (request.getResponseCode() != 200) throw new IOException();
            try (var stream = request.getInputStream()) {
                byte[] data = stream.readNBytes(524289);
                if (data.length > 524288) throw new IOException();
                var payload = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
                var links = select(payload.getAsJsonArray("servers"), active);
                return new Batch(links.isEmpty() ? "no_new_nodes" : "vpnbox", links);
            }
        } catch (IOException | RuntimeException error) { return new Batch("source_unavailable", new JsonArray()); }
        finally { if (request != null) request.disconnect(); }
    }
}
