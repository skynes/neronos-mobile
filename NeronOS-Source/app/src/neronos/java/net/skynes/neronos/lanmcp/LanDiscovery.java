package net.skynes.neronos.lanmcp;

import android.content.Context;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

final class LanDiscovery implements NsdManager.RegistrationListener, AutoCloseable {
    private final NsdManager manager;
    private boolean submitted;

    LanDiscovery(Context context) {
        manager = context.getSystemService(NsdManager.class);
    }

    static String sessionId(String token) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(("neron-mdns:" + token).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, 16);
    }

    void publish(Network network, int port, String token) throws NoSuchAlgorithmException {
        if (manager == null || network == null) return;
        var info = new NsdServiceInfo();
        String id = sessionId(token);
        info.setServiceName("Neron-" + id);
        info.setServiceType("_neron-mcp._tcp");
        info.setAttribute("sid", id);
        info.setNetwork(network);
        info.setPort(port);
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, this);
            submitted = true;
        } catch (RuntimeException unavailable) {
            android.util.Log.w("NeronLan", "mDNS unavailable");
        }
    }

    @Override public void onRegistrationFailed(NsdServiceInfo info, int reason) {
        android.util.Log.w("NeronLan", "mDNS registration failed: " + reason);
    }
    @Override public void onServiceRegistered(NsdServiceInfo info) {}
    @Override public void onServiceUnregistered(NsdServiceInfo info) {}
    @Override public void onUnregistrationFailed(NsdServiceInfo info, int reason) {
        android.util.Log.w("NeronLan", "mDNS removal failed: " + reason);
    }
    @Override public void close() {
        if (!submitted) return;
        try { manager.unregisterService(this); }
        catch (IllegalArgumentException alreadyGone) { }
    }
}
