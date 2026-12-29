package com.f2p.neron.classes.device;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class CastProtocol {
    private static final String PREFIX = "urn:x-cast:com.google.cast.";
    private static final String RECEIVER = "receiver-0";
    private static final String PLAYER = "CC1AD845";
    private final DataInputStream input;
    private final DataOutputStream output;

    static String airplay(Socket socket, String url, BooleanSupplier active) throws IOException {
        String body = "Content-Location: " + url + "\r\nStart-Position: 0.000000\r\n";
        String request = "POST /play HTTP/1.1\r\nHost: " + socket.getInetAddress().getHostAddress() + ":" + socket.getPort()
                + "\r\nUser-Agent: MediaControl/1.0\r\nX-Apple-Session-ID: " + UUID.randomUUID()
                + "\r\nContent-Type: text/parameters\r\nContent-Length: " + body.length() + "\r\n\r\n" + body;
        if (!active.getAsBoolean()) return "blocked";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        byte[] header = new byte[13];
        new DataInputStream(socket.getInputStream()).readFully(header);
        String line = new String(header, StandardCharsets.US_ASCII);
        if (!line.matches("HTTP/1\\.[01] [0-9]{3} ")) return "unavailable";
        return switch (line.substring(9, 12)) {
            case "200", "202", "204" -> "accepted";
            case "401", "403", "470" -> "pairing_required";
            default -> "rejected";
        };
    }

    private static final class LocalCastCertificate implements X509TrustManager {
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException();
        }
        public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
            if (chain == null || chain.length != 1) throw new CertificateException();
            chain[0].checkValidity();
            try { chain[0].verify(chain[0].getPublicKey()); }
            catch (GeneralSecurityException invalid) { throw new CertificateException(invalid); }
        }
    }

    static String google(Socket socket, String url, String mime, BooleanSupplier active) throws IOException, GeneralSecurityException {
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[]{new LocalCastCertificate()}, null);
        try (var channel = (SSLSocket) tls.getSocketFactory().createSocket(socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true)) {
            channel.setSoTimeout(5000);
            channel.startHandshake();
            return new CastProtocol(channel).play(url, mime, active);
        }
    }

    CastProtocol(Socket socket) throws IOException {
        input = new DataInputStream(socket.getInputStream());
        output = new DataOutputStream(socket.getOutputStream());
    }

    private static JsonObject message(String type) {
        var body = new JsonObject();
        body.addProperty("type", type);
        return body;
    }

    String play(String url, String mime, BooleanSupplier active) throws IOException {
        if (!active.getAsBoolean()) return "blocked";
        send(RECEIVER, "tp.connection", message("CONNECT"));
        var launch = message("LAUNCH");
        launch.addProperty("appId", PLAYER);
        launch.addProperty("requestId", 1);
        send(RECEIVER, "receiver", launch);
        var reply = receive(RECEIVER, "receiver", 1);
        if (!"RECEIVER_STATUS".equals(reply.get("type").getAsString())) return "rejected";
        for (var entry : reply.getAsJsonObject("status").getAsJsonArray("applications")) {
            var app = entry.getAsJsonObject();
            if (!PLAYER.equals(app.get("appId").getAsString())) continue;
            String transport = app.get("transportId").getAsString();
            send(transport, "tp.connection", message("CONNECT"));
            var media = new JsonObject();
            media.addProperty("contentId", url);
            media.addProperty("contentType", mime);
            media.addProperty("streamType", "BUFFERED");
            var load = message("LOAD");
            load.addProperty("requestId", 2);
            load.addProperty("autoplay", true);
            load.add("sessionId", app.get("sessionId"));
            load.add("media", media);
            if (!active.getAsBoolean()) return "blocked";
            send(transport, "media", load);
            var result = receive(transport, "media", 2);
            if (!"MEDIA_STATUS".equals(result.get("type").getAsString())) return "rejected";
            var states = result.getAsJsonArray("status");
            if (states.size() == 0) return "rejected";
            return switch (states.get(0).getAsJsonObject().get("playerState").getAsString()) {
                case "PLAYING" -> "playing";
                case "BUFFERING", "PAUSED", "LOADING" -> "accepted";
                default -> "rejected";
            };
        }
        return "unavailable";
    }

    private void send(String target, String namespace, JsonObject body) throws IOException {
        var buffer = new ByteArrayOutputStream();
        buffer.write(8);
        buffer.write(0);
        field(buffer, 2, "sender-0");
        field(buffer, 3, target);
        field(buffer, 4, PREFIX + namespace);
        buffer.write(40);
        buffer.write(0);
        field(buffer, 6, body.toString());
        output.writeInt(buffer.size());
        buffer.writeTo(output);
        output.flush();
    }

    private static void field(ByteArrayOutputStream buffer, int number, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        buffer.write(number * 8 + 2);
        int length = bytes.length;
        while (length >= 128) {
            buffer.write(128 | (length & 127));
            length >>>= 7;
        }
        buffer.write(length);
        buffer.write(bytes);
    }

    private static int varint(ByteBuffer buffer) throws IOException {
        int value = 0;
        for (int shift = 0; shift <= 28 && buffer.hasRemaining(); shift += 7) {
            int part = buffer.get() & 255;
            if (shift == 28 && part > 7) throw new IOException();
            value |= (part & 127) << shift;
            if (part < 128) return value;
        }
        throw new IOException();
    }

    private JsonObject receive(String source, String namespace, int request) throws IOException {
        for (int count = 0; count < 32; count++) {
            int length = input.readInt();
            if (length <= 0 || length > 65536) throw new IOException();
            var buffer = ByteBuffer.allocate(length);
            input.readFully(buffer.array());
            String sender = "", channel = "", payload = "";
            while (buffer.hasRemaining()) {
                int tag = varint(buffer);
                if ((tag & 7) == 0) { varint(buffer); continue; }
                if ((tag & 7) != 2) throw new IOException();
                int size = varint(buffer);
                if (size > buffer.remaining()) throw new IOException();
                String text = new String(buffer.array(), buffer.position(), size, StandardCharsets.UTF_8);
                buffer.position(buffer.position() + size);
                switch (tag >>> 3) {
                    case 2 -> sender = text;
                    case 4 -> channel = text;
                    case 6 -> payload = text;
                }
            }
            if (payload.isEmpty()) continue;
            var body = JsonParser.parseString(payload).getAsJsonObject();
            if (channel.equals(PREFIX + "tp.heartbeat") && "PING".equals(body.get("type").getAsString())) {
                send(RECEIVER, "tp.heartbeat", message("PONG"));
            }
            if (source.equals(sender) && channel.equals(PREFIX + namespace) && body.has("requestId")
                    && body.get("requestId").getAsInt() == request) return body;
        }
        throw new IOException();
    }
}
