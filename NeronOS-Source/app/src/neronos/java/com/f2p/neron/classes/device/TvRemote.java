package com.f2p.neron.classes.device;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import android.net.nsd.NsdManager;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

final class TvRemote {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private final ConnectivityManager manager;
    private final SharedPreferences prefs;
    private final Context app;
    record Found(Network network, String name, InetAddress address, String protocol) {}
    record Device(String id, String name, boolean agent, String protocol) {}

    TvRemote(Context context) {
        app = context.getApplicationContext();
        manager = app.getSystemService(ConnectivityManager.class);
        prefs = app.getSharedPreferences("android_tv_remote", Context.MODE_PRIVATE);
    }

    private Network wifi() {
        Network network = manager.getActiveNetwork();
        var caps = manager.getNetworkCapabilities(network);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? network : null;
    }

    private boolean local(Network network, InetAddress peer) {
        if (network == null || !network.equals(wifi()) || !(peer instanceof Inet4Address) || !peer.isSiteLocalAddress()) return false;
        var links = manager.getLinkProperties(network);
        if (links == null) return false;
        for (var link : links.getLinkAddresses()) if (peer.equals(link.getAddress())) return false;
        for (var link : links.getLinkAddresses()) {
            if (link.getAddress() instanceof Inet4Address && link.getPrefixLength() > 0
                    && new IpPrefix(link.getAddress(), link.getPrefixLength()).contains(peer)) return true;
        }
        return false;
    }

    List<Found> discover() throws Exception {
        var network = wifi();
        if (network == null) throw new IOException();
        var result = new ArrayList<Found>();
        try (var scan = new CastSender.Scan(app.getSystemService(NsdManager.class), network)) {
            scan.start("androidtv", "_androidtvremote2._tcp");
            var smart = new HashMap<String, CastSender.Device>();
            long deadline = System.nanoTime() + 3_200_000_000L;
            try {
                Dlna.discover(network, manager.getLinkProperties(network), smart, () -> network.equals(wifi()), deadline, true);
            } catch (IOException failure) { scan.incomplete = true; }
            Thread.sleep(Math.max(0, (deadline - System.nanoTime()) / 1_000_000));
            synchronized (scan) {
                scan.devices.putAll(smart);
                for (var entry : scan.devices.values()) {
                    var address = entry.address().getAddress();
                    if (local(network, address)) result.add(new Found(network, entry.name(), address, entry.protocol()));
                }
                if (result.isEmpty() && (scan.incomplete || !network.equals(wifi()))) throw new IOException();
            }
        }
        return result;
    }

    List<Device> devices() {
        var result = new ArrayList<Device>();
        for (var entry : prefs.getAll().entrySet()) {
            if (!entry.getKey().startsWith("name:")) continue;
            String id = entry.getKey().substring(5);
            result.add(new Device(id, (String) entry.getValue(), prefs.getBoolean("agent:" + id, false), prefs.getString("protocol:" + id, "androidtv")));
        }
        return result;
    }

    void enable(String id, boolean enabled) {
        prefs.edit().putBoolean("agent:" + id, enabled).apply();
    }

    void forget(String id) throws Exception {
        if (!prefs.edit().remove("name:" + id).remove("pin:" + id).remove("host:" + id).remove("agent:" + id)
                .remove("protocol:" + id).remove("credential:" + id).remove("mac:" + id).commit()) throw new IOException();
        store().deleteEntry("tv-" + id);
    }

    private static String credential(String id, String value, boolean encrypt) throws Exception {
        String alias = "tv-" + id;
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        if (encrypt) {
            var generator = javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, generator.generateKey());
            var encoder = Base64.getEncoder();
            return encoder.encodeToString(cipher.getIV()) + ":" + encoder.encodeToString(cipher.doFinal(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        var parts = value.split(":", 2);
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, store().getKey(alias, null),
                new javax.crypto.spec.GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])));
        return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])), java.nio.charset.StandardCharsets.UTF_8);
    }

    String wakeAddress(String id) { return prefs.getString("mac:" + id, ""); }

    void wakeAddress(String id, String mac) {
        if (!mac.isEmpty()) magic(mac);
        prefs.edit().putString("mac:" + id, mac).apply();
    }

    static byte[] magic(String mac) {
        if (!mac.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}") || mac.equals("00:00:00:00:00:00")) throw new IllegalArgumentException();
        var parts = mac.split(":");
        if ((Integer.parseInt(parts[0], 16) & 1) != 0) throw new IllegalArgumentException();
        byte[] payload = new byte[102];
        Arrays.fill(payload, 0, 6, (byte) 255);
        for (int index = 6; index < payload.length; index++) payload[index] = (byte) Integer.parseInt(parts[index % 6], 16);
        return payload;
    }

    private TvWire.Reply wake(Network network, String mac, BooleanSupplier allowed) throws Exception {
        byte[] packet = magic(mac);
        try (var socket = new DatagramSocket()) {
            network.bindSocket(socket);
            socket.setBroadcast(true);
            if (!allowed.getAsBoolean()) return new TvWire.Reply("blocked", null);
            socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName("255.255.255.255"), 9));
            return new TvWire.Reply("wake_sent", null);
        }
    }

    private static KeyStore store() throws Exception {
        var store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static void generate(String id) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder("tv-" + id, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setCertificateSubject(new X500Principal("CN=NeronOS"))
                .setDigests(KeyProperties.DIGEST_NONE, "SHA-256", "SHA-384", "SHA-512")
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS).build());
        generator.generateKeyPair();
    }

    private static String pin(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    private static final class Identity implements X509KeyManager {
        final X509Certificate certificate;
        final PrivateKey key;
        Identity(String id) throws Exception {
            var store = store();
            certificate = (X509Certificate) store.getCertificate("tv-" + id);
            key = (PrivateKey) store.getKey("tv-" + id, null);
            if (certificate == null || key == null) throw new GeneralSecurityException();
        }
        public String[] getClientAliases(String type, Principal[] issuers) { return new String[]{"tv"}; }
        public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return "tv"; }
        public String[] getServerAliases(String type, Principal[] issuers) { return null; }
        public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return null; }
        public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[]{certificate}; }
        public PrivateKey getPrivateKey(String alias) { return key; }
    }

    private static final class Peer implements X509TrustManager {
        private final String expected;
        Peer(String expected) { this.expected = expected; }
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException { throw new CertificateException(); }
        public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            if (chain.length == 0 || !(chain[0].getPublicKey() instanceof RSAPublicKey key)
                    || key.getModulus().bitLength() < 2048 || expected != null && !expected.equals(pin(key))) throw new CertificateException();
        }
    }

    private final class Connection implements AutoCloseable {
        final Socket raw;
        final Timer timer;
        final SSLSocket socket;
        final TvWire wire;
        final RSAPublicKey client, server;
        Connection(Found found, String id, boolean pairing) throws Exception {
            String expected = prefs.getString("pin:" + id, null);
            if (!pairing && expected == null || !local(found.network, found.address)) throw new IOException();
            var identity = new Identity(id);
            var tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[]{identity}, new TrustManager[]{new Peer(expected)}, null);
            raw = found.network.getSocketFactory().createSocket();
            timer = new Timer(true);
            try {
                timer.schedule(new TimerTask() { public void run() { close(); } }, pairing ? 90000 : 7500);
                int port = pairing ? 6467 : 6466;
                raw.connect(new InetSocketAddress(found.address, port), 2500);
                socket = (SSLSocket) tls.getSocketFactory().createSocket(raw, found.address.getHostAddress(), port, true);
                socket.setSoTimeout(4500);
                socket.startHandshake();
                client = (RSAPublicKey) identity.certificate.getPublicKey();
                server = (RSAPublicKey) socket.getSession().getPeerCertificates()[0].getPublicKey();
                wire = new TvWire(socket.getInputStream(), socket.getOutputStream());
                if (pairing) wire.begin();
            } catch (Exception failure) { close(); throw failure; }
        }
        public void close() {
            timer.cancel();
            try { raw.close(); } catch (IOException ignored) {}
        }
    }

    interface CodePrompt { String request() throws Exception; }

    String pair(Found found, CodePrompt prompt, BooleanSupplier visible, boolean agent) throws Exception {
        if (devices().size() >= 16 || !visible.getAsBoolean() || !local(found.network, found.address)) throw new IOException();
        String id = UUID.randomUUID().toString();
        if (!found.protocol.equals("androidtv")) {
            var paired = SmartTv.pair(found, () -> visible.getAsBoolean() && found.network.equals(wifi()));
            var link = paired.link();
            boolean saved = false;
            try {
                String encrypted = credential(id, link.token(), true);
                if (!visible.getAsBoolean() || !local(found.network, found.address)) throw new IOException();
                saved = prefs.edit().putString("name:" + id, found.name).putString("protocol:" + id, found.protocol)
                        .putString("mac:" + id, paired.mac())
                        .putString("host:" + id, found.address.getHostAddress()).putString("pin:" + id, link.pin())
                        .putString("credential:" + id, encrypted).putBoolean("agent:" + id, agent).commit();
                if (!saved) throw new IOException();
                return id;
            } finally { if (!saved) forget(id); }
        }
        generate(id);
        boolean saved = false;
        try (var connection = new Connection(found, id, true)) {
            String code = prompt.request();
            if (!visible.getAsBoolean() || !local(found.network, found.address)) throw new IOException();
            connection.wire.confirm(connection.client, connection.server, code);
            if (!visible.getAsBoolean() || !local(found.network, found.address)) throw new IOException();
            String key = pin(connection.server);
            saved = prefs.edit().putString("name:" + id, found.name).putString("pin:" + id, key)
                    .putBoolean("agent:" + id, agent).putString("host:" + id, found.address.getHostAddress()).commit();
            if (!saved) throw new IOException();
            for (var device : devices()) if (!device.id.equals(id) && key.equals(prefs.getString("pin:" + device.id, null))) forget(device.id);
            return id;
        } finally { if (!saved) forget(id); }
    }

    TvWire.Reply control(String id, String action, BooleanSupplier allowed) {
        return control(id, action, allowed, null);
    }

    String reconnect(String id, Found found, BooleanSupplier active) {
        BooleanSupplier allowed = () -> active.getAsBoolean() && prefs.getBoolean("agent:" + id, false)
                && found.protocol.equals(prefs.getString("protocol:" + id, "androidtv")) && found.network.equals(wifi());
        if (!id.matches("[a-f0-9-]{36}") || !allowed.getAsBoolean()) return "blocked";
        var reply = control(id, "status", allowed, found);
        if (!Set.of("reported", "connected").contains(reply.status())) return reply.status();
        if (!allowed.getAsBoolean() || !local(found.network, found.address)) return "blocked";
        return prefs.edit().putString("host:" + id, found.address.getHostAddress()).commit() ? "reconnected" : "unknown";
    }

    private TvWire.Reply control(String id, String action, BooleanSupplier allowed, Found candidate) {
        if (!busy.compareAndSet(false, true)) return new TvWire.Reply("busy", null);
        try {
            String host = prefs.getString("host:" + id, null);
            if (host == null || !allowed.getAsBoolean()) return new TvWire.Reply("blocked", null);
            Network network = wifi();
            InetAddress address = candidate == null ? InetAddresses.parseNumericAddress(host) : candidate.address;
            if (!local(network, address)) return new TvWire.Reply("wifi_required", null);
            String protocol = prefs.getString("protocol:" + id, "androidtv");
            var target = new Found(network, "", address, protocol);
            BooleanSupplier current = () -> allowed.getAsBoolean() && prefs.contains("pin:" + id) && network.equals(wifi());
            String mac = prefs.getString("mac:" + id, "");
            if (action.equals("power_on") && !mac.isEmpty()) return wake(network, mac, current);
            if (!protocol.equals("androidtv")) {
                var link = new SmartTv.Link(prefs.getString("pin:" + id, null), credential(id, prefs.getString("credential:" + id, ""), false));
                return SmartTv.control(target, link, action, current);
            }
            try (var connection = new Connection(target, id, false)) {
                return connection.wire.control(action, () -> allowed.getAsBoolean() && prefs.contains("pin:" + id)
                        && network.equals(wifi()));
            }
        } catch (SSLHandshakeException invalid) { return new TvWire.Reply("check_pairing", null); }
        catch (Exception failure) { return new TvWire.Reply("unavailable", null); }
        finally { busy.set(false); }
    }

    static JsonObject call(Context app, String tool, JsonObject args, BooleanSupplier active) {
        var remote = new TvRemote(app);
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null || !active.getAsBoolean()) return result;
        if (tool.equals("nos_tv_list") && args.size() == 0) {
            var list = new JsonArray();
            for (var device : remote.devices()) if (device.agent) {
                var item = new JsonObject();
                item.addProperty("tv_id", device.id);
                item.addProperty("name", device.name);
                item.addProperty("platform", device.protocol);
                item.addProperty("wake_configured", !remote.prefs.getString("mac:" + device.id, "").isEmpty());
                list.add(item);
            }
            result.addProperty("status", "reported");
            result.add("devices", list);
            return result;
        }
        for (var value : args.entrySet()) if (!value.getValue().isJsonPrimitive() || !value.getValue().getAsJsonPrimitive().isString()) return result;
        if (!args.has("tv_id")) return result;
        String id = args.get("tv_id").getAsString();
        if (!id.matches("[a-f0-9-]{36}")) return result;
        if (tool.equals("nos_tv_rename") && args.size() == 2 && args.has("name") && remote.prefs.getBoolean("agent:" + id, false)
                && grant.equals(RemoteAccess.fullGrant(app)) && active.getAsBoolean()) {
            String name = args.get("name").getAsString().trim();
            if (!name.matches("[\\p{L}\\p{N} ._-]{1,48}")) return result;
            result.addProperty("status", remote.prefs.edit().putString("name:" + id, name).commit() ? "renamed" : "unknown");
            return result;
        }
        if (tool.equals("nos_tv_unpair") && args.size() == 1 && remote.prefs.getBoolean("agent:" + id, false)
                && grant.equals(RemoteAccess.fullGrant(app)) && active.getAsBoolean()) {
            try { remote.forget(id); result.addProperty("status", "forgotten_locally"); }
            catch (Exception failure) { result.addProperty("status", "unknown"); }
            return result;
        }
        String action;
        if (tool.equals("nos_tv_status") && args.size() == 1) action = "status";
        else if (tool.equals("nos_tv_key") && args.size() == 2 && args.has("key") && TvWire.KEYS.containsKey(args.get("key").getAsString())) action = args.get("key").getAsString();
        else if (tool.equals("nos_tv_channel") && args.size() == 2 && args.has("channel") && args.get("channel").getAsString().matches("[0-9]{1,4}")) action = args.get("channel").getAsString();
        else return result;
        var reply = remote.control(id, action, () -> active.getAsBoolean() && grant.equals(RemoteAccess.fullGrant(app))
                && remote.prefs.getBoolean("agent:" + id, false));
        result.addProperty("status", reply.status());
        if (reply.on() != null) result.addProperty("on", reply.on());
        return result;
    }
}
