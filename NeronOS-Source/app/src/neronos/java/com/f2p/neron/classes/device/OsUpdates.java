package com.f2p.neron.classes.device;

import android.content.Context;
import android.os.Build;
import com.f2p.neron.BuildConfig;
import java.io.IOException;
import java.net.ConnectException;
import java.net.CookieHandler;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import net.skynes.neronos.bridge.BridgePolicy;

public final class OsUpdates {
    static final String GLOBAL = "https://neron.one";
    static final String RU = "https://neron-ai.ru";

    record Request(String origin, String inventory) {}

    interface Probe { int status(String origin) throws IOException; }

    static boolean allowedOrigin(String origin) {
        return OsPlatform.LOCAL ? "https://neronos.test".equals(origin) : GLOBAL.equals(origin) || RU.equals(origin);
    }

    static String selectOrigin(String preferred, Probe probe) throws IOException {
        if (!GLOBAL.equals(preferred) && !RU.equals(preferred)) throw new IOException("Invalid update origin");
        for (String origin : new String[]{preferred, RU.equals(preferred) ? GLOBAL : RU}) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Update cancelled");
            try {
                int status = probe.status(origin);
                if (status == 200) return origin;
                if (status != 502 && status != 503 && status != 504) throw new IOException("Update route refused");
            } catch (ConnectException | UnknownHostException | NoRouteToHostException | SocketTimeoutException unavailable) {
                continue;
            }
        }
        throw new IOException("No update route available");
    }

    private static int probe(String origin) throws IOException {
        var connection = (HttpsURLConnection) new URL(origin + "/api/version").openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(2000);
            connection.setReadTimeout(2000);
            int status = connection.getResponseCode();
            String type = connection.getContentType();
            if (status == 200 && (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim()))) {
                throw new IOException("Invalid update route");
            }
            return status;
        } finally { connection.disconnect(); }
    }

    private OsUpdates() {}

    public static final class ApkSource {
        private final Context context;
        private final Request request;
        private final OsReplica replica;

        public ApkSource(Context context) throws Exception {
            this.context = context;
            request = prepare(context, true);
            replica = OsReplica.select(context, request);
        }

        public HttpsURLConnection release() throws Exception {
            return replica == null ? publicRequest(request, "apk/release") : replica.feed(context, true);
        }

        public java.io.InputStream download(String digest, long size) throws Exception {
            var artifact = new SealedUpdateStream.Artifact("apk", digest, size, 0);
            if (replica != null) return replica.download(context, artifact);
            var connection = publicRequest(prepare(context, true), artifact.resource());
            try {
                if (connection.getResponseCode() != 200 || connection.getContentLengthLong() != size
                        || connection.getHeaderField("Content-Range") != null
                        || connection.getContentEncoding() != null && !"identity".equalsIgnoreCase(connection.getContentEncoding())) throw new IOException();
                return OsReplica.stream(connection);
            } catch (Exception failure) {
                connection.disconnect();
                throw failure;
            }
        }
    }

    private static HttpsURLConnection publicRequest(Request request, String resource) throws IOException {
        var connection = (HttpsURLConnection) new URL(request.origin() + "/api/neron/v1/os-updates/public/" + resource).openConnection();
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("X-Neron-Update", request.inventory());
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Cache-Control", "no-store");
        return connection;
    }

    static Request prepare(Context context, boolean apk) throws Exception {
        OsPlatform.requireNetwork(context, () -> !Thread.currentThread().isInterrupted(), true);
        if (CookieHandler.getDefault() != null) throw new IOException();
        String origin = OsPlatform.origin();
        if (!allowedOrigin(origin)) throw new IOException("Invalid update origin");
        if (BuildConfig.NERON_AUTO_REGION && !OsPlatform.LOCAL) {
            android.os.Trace.beginSection("Neron.OTA.selectOrigin");
            try {
                origin = selectOrigin(origin, OsUpdates::probe);
            } finally {
                android.os.Trace.endSection();
            }
        }
        if (CookieHandler.getDefault() != null || Thread.currentThread().isInterrupted()) throw new IOException();
        return new Request(origin, inventory(context, apk));
    }

    static String inventory(Context context, boolean apk) throws Exception {
        if (!"husky".equals(Build.DEVICE) || !Build.VERSION.INCREMENTAL.matches("[0-9]{1,128}")
                || "neronos-husky-dev11".equals(Build.HOST) != "1797838644".equals(Build.VERSION.INCREMENTAL)
                || !(UpdateChannel.supportsOta(Build.HOST) || apk && "neronos-husky-dev11".equals(Build.HOST))) {
            throw new IOException("Unsupported update base");
        }
        String base = Build.DEVICE + " " + Build.HOST + " " + Build.VERSION.INCREMENTAL + " "
                + UpdateChannel.current(context).id + " " + UpdateChannel.bucket(context);
        if (!apk) return base;
        var manager = context.getPackageManager();
        return base + " " + manager.getPackageInfo(BridgePolicy.CLIENT, 0).getLongVersionCode() + " "
                + manager.getPackageInfo(BridgePolicy.SYSTEM, 0).getLongVersionCode();
    }
}
