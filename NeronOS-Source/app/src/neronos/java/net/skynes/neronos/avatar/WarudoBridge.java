package net.skynes.neronos.avatar;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Sends Neron scene actions to the local Warudo raw WebSocket pipeline. */
final class WarudoBridge implements AutoCloseable {
    private static final String TAG = "WarudoBridge";
    private static final int DEFAULT_PORT = 19190;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "neron-warudo-bridge");
        thread.setDaemon(true);
        return thread;
    });
    private final String host;
    private final int port;
    private final boolean enabled;
    private final SecureRandom random = new SecureRandom();

    WarudoBridge(Context context) {
        SharedPreferences preferences = context.getSharedPreferences("neron.avatar", Context.MODE_PRIVATE);
        host = preferences.getString("warudo_host", "127.0.0.1").trim();
        port = parsePort(preferences.getString("warudo_port", Integer.toString(DEFAULT_PORT)));
        enabled = preferences.getBoolean("warudo_bridge_enabled", true) && !host.isEmpty();
    }

    void action(String action) {
        if (!enabled || action == null || action.isBlank()) return;
        executor.execute(() -> send(action));
    }

    private void send(String action) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 800);
            socket.setSoTimeout(1200);
            OutputStream output = socket.getOutputStream();
            InputStream input = socket.getInputStream();
            byte[] keyBytes = new byte[16];
            random.nextBytes(keyBytes);
            String key = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String request = "GET / HTTP/1.1\r\n"
                    + "Host: " + host + ":" + port + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            output.write(request.getBytes(StandardCharsets.US_ASCII));
            output.flush();
            if (!readHandshake(input)) return;
            writeTextFrame(output, "{\"action\":\"" + escape(action) + "\"}");
            output.flush();
        } catch (IOException failure) {
            Log.d(TAG, "Warudo bridge unavailable at " + host + ":" + port, failure);
        }
    }

    private boolean readHandshake(InputStream input) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        int previous = -1;
        int current;
        while (response.size() < 8192 && (current = input.read()) != -1) {
            response.write(current);
            if (previous == '\r' && current == '\n') {
                byte[] bytes = response.toByteArray();
                int n = bytes.length;
                if (n >= 4 && bytes[n - 4] == '\r' && bytes[n - 3] == '\n'
                        && bytes[n - 2] == '\r' && bytes[n - 1] == '\n') break;
            }
            previous = current;
        }
        String text = response.toString(StandardCharsets.US_ASCII.name());
        return text.startsWith("HTTP/1.1 101") || text.startsWith("HTTP/1.0 101");
    }

    private void writeTextFrame(OutputStream output, String text) throws IOException {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        if (payload.length >= 126) throw new IOException("Warudo action is too large");
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        output.write(0x81);
        output.write(0x80 | payload.length);
        output.write(mask);
        for (int i = 0; i < payload.length; i++) output.write(payload[i] ^ mask[i & 3]);
    }

    private static String escape(String action) {
        return action.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static int parsePort(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value >= 1 && value <= 65535 ? value : DEFAULT_PORT;
        } catch (RuntimeException ignored) {
            return DEFAULT_PORT;
        }
    }

    @Override public void close() {
        executor.shutdownNow();
        try { executor.awaitTermination(300, TimeUnit.MILLISECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
