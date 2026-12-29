package com.f2p.neron.classes.device;

import android.net.Network;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.*;
import javax.net.ssl.*;

final class TvSocket implements AutoCloseable {
    private final Socket raw;
    private final SSLSocket socket;
    private final DataInputStream input;
    private final OutputStream output;
    private final Timer deadline;
    private final SecureRandom random = new SecureRandom();
    final String pin;

    private static String fingerprint(X509Certificate cert) throws CertificateException {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.getPublicKey().getEncoded()));
        } catch (NoSuchAlgorithmException invalid) { throw new CertificateException(invalid); }
    }

    private static SSLSocketFactory factory(String expected) throws Exception {
        var tls = SSLContext.getInstance("TLS");
        var trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException { throw new CertificateException(); }
            public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                if (chain.length == 0 || expected != null && !expected.equals(fingerprint(chain[0]))) throw new CertificateException();
            }
        };
        tls.init(null, new TrustManager[]{trust}, null);
        return tls.getSocketFactory();
    }

    static JsonObject samsungInfo(Network network, InetAddress address, String expected) throws Exception {
        if (expected == null || expected.isEmpty()) throw new CertificateException();
        try (var connection = network.getSocketFactory().createSocket()) {
            var timer = new Timer(true);
            try {
                timer.schedule(new TimerTask() {
                    public void run() { try { connection.close(); } catch (IOException ignored) {} }
                }, 2500);
                connection.connect(new InetSocketAddress(address, 8002), 1200);
                String host = address.getHostAddress();
                try (var secure = (SSLSocket) factory(expected).createSocket(connection, host, 8002, true)) {
                    secure.setSoTimeout(1500);
                    secure.startHandshake();
                    String query = "GET /api/v2/ HTTP/1.1\r\nHost: " + host + ":8002\r\nConnection: close\r\n\r\n";
                    secure.getOutputStream().write(query.getBytes(StandardCharsets.US_ASCII));
                    return JsonParser.parseString(Dlna.read(new BufferedInputStream(secure.getInputStream()))).getAsJsonObject();
                }
            } finally { timer.cancel(); }
        }
    }

    void finishPairing() throws IOException {
        socket.setSoTimeout(2000);
        deadline.schedule(new TimerTask() { public void run() { close(); } }, 2500);
    }

    TvSocket(Network network, InetAddress address, int port, String path, String expected, boolean pairing) throws Exception {
        if (!pairing && (expected == null || expected.isEmpty())) throw new CertificateException();
        var sockets = factory(expected);
        raw = network.getSocketFactory().createSocket();
        deadline = new Timer(true);
        try {
            deadline.schedule(new TimerTask() { public void run() { close(); } }, pairing ? 65000 : 6500);
            raw.connect(new InetSocketAddress(address, port), 2000);
            String host = address.getHostAddress();
            socket = (SSLSocket) sockets.createSocket(raw, host, port, true);
            socket.setSoTimeout(3500);
            socket.startHandshake();
            pin = fingerprint((X509Certificate) socket.getSession().getPeerCertificates()[0]);
            input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            output = socket.getOutputStream();
            byte[] nonce = new byte[16];
            random.nextBytes(nonce);
            String key = Base64.getEncoder().encodeToString(nonce);
            String request = "GET " + path + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
            output.write(request.getBytes(StandardCharsets.US_ASCII));
            output.flush();
            handshake(input, key);
            if (pairing) socket.setSoTimeout(60000);
        } catch (Exception failure) { close(); throw failure; }
    }

    static void handshake(InputStream input, String key) throws Exception {
        String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        var header = new StringBuilder();
        while (header.length() < 8192) {
            int next = input.read();
            if (next < 0) throw new EOFException();
            header.append((char) next);
            if (next == 10 && header.length() >= 4 && header.substring(header.length() - 4).equals("\r\n\r\n")) {
                if (!header.toString().startsWith("HTTP/1.1 101 ")) throw new IOException();
                for (String line : header.toString().split("\r\n")) {
                    if (line.regionMatches(true, 0, "Sec-WebSocket-Accept:", 0, 21) && line.substring(21).trim().equals(accept)) return;
                }
                break;
            }
        }
        throw new IOException();
    }

    private void frame(int opcode, byte[] payload) throws IOException {
        if (payload.length > 65535) throw new IOException();
        var data = new ByteArrayOutputStream();
        data.write(128 | opcode);
        if (payload.length < 126) data.write(128 | payload.length);
        else { data.write(254); data.write(payload.length >>> 8); data.write(payload.length); }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        data.write(mask);
        for (int index = 0; index < payload.length; index++) data.write(payload[index] ^ mask[index & 3]);
        output.write(data.toByteArray());
        output.flush();
    }

    void send(String text) throws IOException { frame(1, text.getBytes(StandardCharsets.UTF_8)); }

    JsonObject receive() throws IOException {
        var message = new ByteArrayOutputStream();
        boolean started = false;
        for (int count = 0; count < 32; count++) {
            int first = input.readUnsignedByte(), length = input.readUnsignedByte();
            int opcode = first & 15;
            if ((first & 112) != 0 || length >= 128 || opcode == 8) throw new IOException();
            long size = length == 126 ? input.readUnsignedShort() : length == 127 ? input.readLong() : length;
            if (size < 0 || size > 65536 - message.size()) throw new IOException();
            byte[] payload = new byte[(int) size];
            input.readFully(payload);
            if (opcode == 9 || opcode == 10) {
                if (size > 125 || first < 128) throw new IOException();
                if (opcode == 9) frame(10, payload);
                continue;
            }
            if (opcode != (started ? 0 : 1)) throw new IOException();
            started = true;
            message.write(payload);
            if (first >= 128) return JsonParser.parseString(message.toString("UTF-8")).getAsJsonObject();
        }
        throw new IOException();
    }

    public void close() {
        deadline.cancel();
        try { raw.close(); } catch (IOException ignored) {}
    }
}
