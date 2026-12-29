package net.skynes.neronos.lanmcp;

import android.net.Network;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

final class LanReturn {
    private record Target(InetSocketAddress socket, String nonce) {}
    private volatile Target target;
    private long sequence;
    private int port;

    synchronized void bind(java.net.ServerSocket server, InetAddress address) throws java.io.IOException {
        server.setReuseAddress(true);
        try {
            server.bind(new InetSocketAddress(address, port), 2);
        } catch (java.net.BindException busy) {
            if (port == 0) throw busy;
            server.bind(new InetSocketAddress(address, 0), 2);
        }
        port = server.getLocalPort();
    }

    synchronized void register(InetAddress peer, JSONObject params) {
        int port = params.optInt("port", 0);
        String nonce = params.optString("nonce", "");
        if (!peer.isSiteLocalAddress() || port < 1024 || port > 65535 || !nonce.matches("[A-Za-z0-9_-]{22}")) return;
        target = new Target(new InetSocketAddress(peer, port), nonce);
    }

    static String packet(String token, String nonce, long number, String endpoint) throws GeneralSecurityException {
        String body = number + ":" + endpoint;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
        byte[] signature = mac.doFinal(("neron-roam-v1:" + nonce + ":" + body).getBytes(StandardCharsets.US_ASCII));
        return body + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
    }

    synchronized void announce(Network network, String token, String endpoint, BooleanSupplier active) {
        Target destination = target;
        if (destination == null) return;
        long number = ++sequence;
        new Thread(() -> {
            try (var socket = new DatagramSocket()) {
                network.bindSocket(socket);
                byte[] bytes = packet(token, destination.nonce(), number, endpoint).getBytes(StandardCharsets.US_ASCII);
                var message = new DatagramPacket(bytes, bytes.length, destination.socket());
                for (int delay : new int[]{0, 400, 1200, 3000}) {
                    if (delay > 0) Thread.sleep(delay);
                    if (destination != target || !active.getAsBoolean()) return;
                    socket.send(message);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException | GeneralSecurityException | SecurityException unavailable) {
                android.util.Log.w("NeronLan", "Return notification unavailable");
            }
        }, "lan-return").start();
    }
}
