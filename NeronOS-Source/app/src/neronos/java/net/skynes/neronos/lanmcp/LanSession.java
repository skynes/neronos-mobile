package net.skynes.neronos.lanmcp;

import android.app.KeyguardManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.NetworkCapabilities;
import android.net.Network;
import android.os.PowerManager;
import com.f2p.neron.R;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.function.Consumer;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

final class LanSession implements AutoCloseable {
    private static final String ALIAS = "lan-mcp-tls";
    private final Context context;
    private volatile boolean closed;
    private volatile SSLServerSocket listener;
    private volatile SSLSocket peer;

    private final int mode;
    private volatile UsbBridge bridge;

    private final String token;
    private final boolean routed;
    private final LanReturn returnPath;
    private volatile Network network;
    private volatile LinkAddress boundLink;

    static String newToken() {
        byte[] random = new byte[18];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    LanSession(Context context, int mode, String wifiToken, boolean routed, LanReturn returnPath) {
        this.returnPath = returnPath;
        this.context = context;
        this.mode = mode;
        this.token = mode == R.id.lan_wifi ? java.util.Objects.requireNonNull(wifiToken) : newToken();
        this.routed = routed;
    }

    private LinkAddress wifi() throws IOException {
        var manager = context.getSystemService(ConnectivityManager.class);
        if (network == null || !network.equals(manager.getActiveNetwork())) throw new IOException("Network changed");
        var caps = manager.getNetworkCapabilities(network);
        var links = manager.getLinkProperties(network);
        if (caps != null && links != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
            for (var link : links.getLinkAddresses()) {
                if (link.getAddress() instanceof Inet4Address && link.getAddress().isSiteLocalAddress()) return link;
            }
        }
        throw new IOException("Wi-Fi unavailable");
    }

    boolean onCurrentWifi() {
        try { return !closed && boundLink != null && boundLink.equals(wifi()); }
        catch (IOException unavailable) { return false; }
    }

    static boolean acceptsPeer(android.net.IpPrefix subnet, java.net.InetAddress peer, boolean routed) {
        return peer instanceof Inet4Address && peer.isSiteLocalAddress() && (subnet.contains(peer) || routed);
    }

    private boolean active(LinkAddress link) throws IOException {
        return !closed && LanService.visible(context) && (link == null || link.equals(wifi()));
    }

    private boolean unlocked() {
        return !context.getSystemService(KeyguardManager.class).isKeyguardLocked()
                && context.getSystemService(PowerManager.class).isInteractive();
    }

    private static synchronized KeyStore keys() throws Exception {
        var store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            var generator = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE).build());
            generator.generateKeyPair();
        }
        return store;
    }

    void serve(Consumer<String> display) throws Exception {
        if (mode == R.id.lan_wifi) network = context.getSystemService(ConnectivityManager.class).getActiveNetwork();
        var link = mode == R.id.lan_wifi ? wifi() : null;
        boundLink = link;
        var address = link == null ? java.net.InetAddress.getByName("127.0.0.1") : link.getAddress();
        var store = keys();
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, null);
        var keys = (javax.net.ssl.X509KeyManager) managers.getKeyManagers()[0];
        var tls = SSLContext.getInstance("TLS");
        tls.init(new javax.net.ssl.KeyManager[]{new LanKeyManager(keys)}, mode == R.id.lan_adb
                ? new javax.net.ssl.TrustManager[]{new TrustedPc(context)} : null, null);
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String pin = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(store.getCertificate(ALIAS).getEncoded()));
        String scope = (java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID()).replace("-", "");
        try (var server = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket();
             var discovery = new LanDiscovery(context)) {
            listener = server;
            if (!active(link)) return;
            server.setEnabledProtocols(new String[]{"TLSv1.3"});
            if (mode == R.id.lan_adb) server.setWantClientAuth(true);
            if (returnPath != null) returnPath.bind(server, address);
            else server.bind(new InetSocketAddress(address, 0), 2);
            server.setSoTimeout(1500);
            if (link != null) discovery.publish(network, server.getLocalPort(), token);
            String endpoint = address.getHostAddress() + ":" + server.getLocalPort();
            if (mode == R.id.lan_adb) endpoint = "adb:" + server.getLocalPort();
            if (mode == R.id.lan_accessory) {
                bridge = new UsbBridge();
                if (closed || !unlocked()) return;
                bridge.open(context, address, server.getLocalPort());
                endpoint = "aoa:1";
            }
            display.accept(endpoint + "\n" + pin + "\n" + token);
            if (returnPath != null) returnPath.announce(network, token, endpoint, this::onCurrentWifi);
            var subnet = link == null ? null : new android.net.IpPrefix(address, link.getPrefixLength());
            while (active(link)) {
                try (var client = (SSLSocket) server.accept()) {
                    peer = client;
                    if (!active(link)) return;
                    if (bridge != null && client.getPort() != bridge.port()) continue;
                    if (!unlocked() || (subnet != null && !acceptsPeer(subnet, client.getInetAddress(), routed))) continue;
                    client.setSoTimeout(bridge == null ? 5000 : 0);
                    client.startHandshake();
                    client.setSoTimeout(5000);
                    var input = new BufferedInputStream(client.getInputStream());
                    String presented = line(input, 64);
                    boolean trusted = mode == R.id.lan_adb && presented.equals("trusted-v1");
                    String key = trusted ? TrustedPc.fingerprint(client.getSession().getPeerCertificates()[0]) : null;
                    String access = trusted ? TrustedPc.scope(context, key) : scope;
                    if (access == null || !trusted && !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
                        if (bridge != null) return;
                        continue;
                    }
                    java.util.function.BooleanSupplier authorized = () -> !trusted || access.equals(TrustedPc.scope(context, key));
                    if (trusted) monitor(client, authorized);
                    var rpc = new PhoneRpc(context, access, () -> {
                        try { return peer == client && !client.isClosed() && active(link) && unlocked() && authorized.getAsBoolean(); }
                        catch (IOException unavailable) { return false; }
                    });
                    if (returnPath != null) rpc.onReturn = params -> returnPath.register(client.getInetAddress(), params);
                    client.setKeepAlive(true);
                    client.setSoTimeout(0);
                    while (active(link) && unlocked() && authorized.getAsBoolean()) {
                        String request = line(input, 131072);
                        if (!active(link) || !unlocked() || !authorized.getAsBoolean()) break;
                        org.json.JSONObject reply;
                        android.os.Trace.beginSection("Neron.LAN.rpc");
                        try {
                            reply = rpc.handle(request);
                        } finally {
                            android.os.Trace.endSection();
                        }
                        if (reply != null && active(link) && unlocked() && authorized.getAsBoolean()) client.getOutputStream().write((reply + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                } catch (IOException disconnected) {
                    if (server.isClosed() || bridge != null) return;
                } finally { peer = null; }
                if (bridge != null) return;
            }
        }
    }

    private void monitor(SSLSocket client, java.util.function.BooleanSupplier authorized) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (peer != client || client.isClosed()) return;
            if (authorized.getAsBoolean()) monitor(client, authorized);
            else new Thread(() -> shutdown(client), "adb-revoke").start();
        }, 1000);
    }

    private static String line(BufferedInputStream input, int limit) throws IOException {
        byte[] bytes = new byte[limit];
        for (int index = 0; index < limit; index++) {
            int value = input.read();
            if (value == -1) throw new IOException();
            if (value == '\n') return new String(bytes, 0, index, StandardCharsets.UTF_8);
            bytes[index] = (byte) value;
        }
        throw new IOException();
    }

    private static void shutdown(Closeable socket) {
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }

    void disconnect() {
        var client = peer;
        if (client != null) new Thread(() -> shutdown(client), "lan-disconnect").start();
    }

    private static final class LanKeyManager extends javax.net.ssl.X509ExtendedKeyManager {
        private final javax.net.ssl.X509KeyManager keys;
        LanKeyManager(javax.net.ssl.X509KeyManager keys) { this.keys = keys; }
        @Override public String[] getClientAliases(String type, java.security.Principal[] issuers) { return null; }
        @Override public String chooseClientAlias(String[] types, java.security.Principal[] issuers, java.net.Socket socket) { return null; }
        @Override public String[] getServerAliases(String type, java.security.Principal[] issuers) {
            return "EC".equals(type) ? new String[]{ALIAS} : null;
        }
        @Override public String chooseServerAlias(String type, java.security.Principal[] issuers, java.net.Socket socket) {
            return "EC".equals(type) ? ALIAS : null;
        }
        @Override public String chooseEngineServerAlias(String type, java.security.Principal[] issuers, javax.net.ssl.SSLEngine engine) {
            return chooseServerAlias(type, issuers, null);
        }
        @Override public java.security.cert.X509Certificate[] getCertificateChain(String alias) {
            return ALIAS.equals(alias) ? keys.getCertificateChain(alias) : null;
        }
        @Override public java.security.PrivateKey getPrivateKey(String alias) {
            return ALIAS.equals(alias) ? keys.getPrivateKey(alias) : null;
        }
    }

    void stop() {
        closed = true;
        new Thread(this::close, "lan-close").start();
    }

    @Override public void close() {
        closed = true;
        shutdown(listener);
        shutdown(bridge);
        shutdown(peer);
    }
}
