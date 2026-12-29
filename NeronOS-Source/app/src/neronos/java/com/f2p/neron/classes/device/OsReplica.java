package com.f2p.neron.classes.device;

import android.content.Context;
import com.f2p.neron.BuildConfig;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.CookieHandler;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

final class OsReplica {
    private static final String IT = OsUpdates.GLOBAL + "/api/neron/v1/os-updates/";
    private static final String CACHE = "https://downloads.neron-ai.ru/v1/replica/download";
    private final OsRegistration.State binding;
    private final String inventory;

    private OsReplica(OsRegistration.State binding, String inventory) {
        this.binding = binding;
        this.inventory = inventory;
    }

    private static <Result> Result onWorker(Callable<Result> operation) throws Exception {
        var work = OsPlatform.WORKER.submit(operation);
        try { return work.get(35, TimeUnit.SECONDS); }
        catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw cancelled;
        } finally { work.cancel(true); }
    }

    static OsReplica select(Context context, OsUpdates.Request request) throws Exception {
        if (!BuildConfig.NERON_SEALED_UPDATES || OsPlatform.LOCAL || !OsUpdates.RU.equals(request.origin())) return null;
        var state = onWorker(() -> OsPlatform.client(context).cached());
        if (state == null || !state.linked()) return null;
        String inventory = OsUpdates.inventory(context, true);
        if (!inventory.equals(request.inventory()) && !inventory.startsWith(request.inventory() + " ")) throw new IOException();
        return new OsReplica(state, privateInventory(inventory));
    }

    static String privateInventory(String inventory) throws IOException {
        String[] fields = inventory.split(" ", -1);
        if (fields.length != 7 || !fields[3].matches("stable|beta") || !fields[5].matches("[1-9][0-9]{0,9}")
                || !fields[6].matches("[1-9][0-9]{0,9}")) throw new IOException();
        return String.join(" ", fields[0], fields[1], fields[2], fields[5], fields[6], "check", fields[3]);
    }

    private static HttpsURLConnection connect(String address) throws IOException {
        if (Thread.currentThread().isInterrupted() || CookieHandler.getDefault() != null) throw new IOException();
        var connection = (HttpsURLConnection) new URL(address).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Cache-Control", "no-store");
        return connection;
    }

    private HttpsURLConnection authorize(Context context, String resource, boolean ticket) throws Exception {
        String proof = onWorker(() -> {
            if (!inventory.equals(privateInventory(OsUpdates.inventory(context, true)))) throw new IOException();
            return OsPlatform.client(context, () -> !Thread.currentThread().isInterrupted()).updateProof(binding, resource, inventory);
        });
        var connection = connect(IT + (ticket ? "replica/" : "") + resource);
        connection.setRequestProperty("Authorization", "NeronUpdate " + proof);
        return connection;
    }

    HttpsURLConnection feed(Context context, boolean apk) throws Exception {
        return authorize(context, apk ? "apk/release" : "ota/feed", false);
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid update response");
    }

    static final class Grant {
        final String ticket;
        final byte[] key;
        private Grant(String ticket, String key) {
            this.ticket = ticket;
            this.key = HexFormat.of().parseHex(key);
        }
    }

    static Grant parse(String body, SealedUpdateStream.Artifact artifact) throws IOException {
        try (var reader = new JsonReader(new StringReader(body))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            var fields = new HashSet<String>();
            String key = null, ticket = null;
            while (reader.hasNext()) {
                String name = reader.nextName();
                require(fields.add(name));
                switch (name) {
                    case "version", "size", "offset" -> {
                        long expected = name.equals("version") ? 1 : name.equals("size") ? artifact.size() : artifact.offset();
                        require(reader.peek() == JsonToken.NUMBER && Long.toString(expected).equals(reader.nextString()));
                    }
                    case "kind", "sha256" -> require(reader.peek() == JsonToken.STRING
                            && (name.equals("kind") ? artifact.kind() : artifact.hash()).equals(reader.nextString()));
                    case "ticket", "key" -> {
                        require(reader.peek() == JsonToken.STRING);
                        String hex = reader.nextString();
                        require(hex.matches("[a-f0-9]{64}"));
                        if (name.equals("key")) key = hex;
                        else ticket = hex;
                    }
                    default -> throw new IOException();
                }
            }
            reader.endObject();
            require(reader.peek() == JsonToken.END_DOCUMENT && fields.size() == 7 && ticket != null && key != null);
            return new Grant(ticket, key);
        } catch (IllegalStateException invalid) { throw new IOException(); }
    }

    private static void checkHeaders(HttpURLConnection connection, String type) throws IOException {
        String content = connection.getContentType();
        String cache = connection.getHeaderField("Cache-Control");
        require(content != null && type.equalsIgnoreCase(content.split(";", 2)[0].trim()) && cache != null
                && Arrays.stream(cache.split(",")).anyMatch(field -> field.trim().equalsIgnoreCase("no-store"))
                && (connection.getContentEncoding() == null || "identity".equalsIgnoreCase(connection.getContentEncoding())));
    }

    private Grant issue(Context context, SealedUpdateStream.Artifact artifact) throws Exception {
        var connection = authorize(context, artifact.resource(), true);
        try {
            connection.setRequestMethod("POST");
            connection.setRequestProperty("X-Neron-Offset", Long.toString(artifact.offset()));
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(0);
            connection.getOutputStream().close();
            require(connection.getResponseCode() == 200);
            checkHeaders(connection, "application/json");
            try (var input = connection.getInputStream()) {
                byte[] body = input.readNBytes(4097);
                try {
                    require(body.length <= 4096);
                    return parse(new String(body, StandardCharsets.UTF_8), artifact);
                } finally { Arrays.fill(body, (byte) 0); }
            }
        } finally { connection.disconnect(); }
    }

    static void checkDownload(HttpURLConnection connection, SealedUpdateStream.Artifact artifact) throws IOException {
        boolean resume = artifact.offset() > 0;
        String range = "bytes " + artifact.start() + "-" + (artifact.length() - 1) + "/" + artifact.length();
        require(connection.getResponseCode() == (resume ? 206 : 200)
                && connection.getContentLengthLong() == artifact.length() - artifact.start()
                && Objects.equals(connection.getHeaderField("Content-Range"), resume ? range : null));
        checkHeaders(connection, "application/octet-stream");
    }

    InputStream download(Context context, SealedUpdateStream.Artifact artifact) throws Exception {
        Grant grant = issue(context, artifact);
        try {
            var connection = connect(CACHE);
            try {
                connection.setRequestProperty("Authorization", "NeronReplica " + grant.ticket);
                connection.setRequestProperty("X-Neron-Offset", Long.toString(artifact.offset()));
                if (artifact.offset() > 0) connection.setRequestProperty("Range", "bytes=" + artifact.start() + "-");
                checkDownload(connection, artifact);
                return new SealedUpdateStream(stream(connection), artifact, grant.key);
            } catch (Exception failure) {
                connection.disconnect();
                throw failure;
            }
        } finally { Arrays.fill(grant.key, (byte) 0); }
    }

    static InputStream stream(HttpURLConnection connection) throws IOException {
        return new FilterInputStream(connection.getInputStream()) {
            @Override public void close() throws IOException {
                try { super.close(); } finally { connection.disconnect(); }
            }
        };
    }
}
