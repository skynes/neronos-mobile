package com.f2p.neron.classes.device;

import android.net.VpnService;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.xrayrust.mobile.*;

final class RustTunnel implements AutoCloseable {
    private final NeronVpnService service;
    private final int descriptor;
    private final String password = UUID.randomUUID().toString();
    private final int port;
    private XrayCore core;
    private String config;

    RustTunnel(NeronVpnService service, int descriptor, String config) throws IOException {
        this.service = service;
        this.descriptor = descriptor;
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        start(config);
    }

    static String profile(String source, int port, String password) {
        var json = JsonParser.parseString(source).getAsJsonObject();
        if (!json.has("routing")) json.remove("burstObservatory");
        var inputs = new com.google.gson.JsonArray();
        var gson = new Gson();
        inputs.add(gson.toJsonTree(Map.of("protocol", "tun")));
        if (port != 0) {
            var account = Map.of("user", "neron", "pass", password);
            var proxy = Map.of("protocol", "http", "listen", "127.0.0.1", "port", port,
                    "settings", Map.of("accounts", List.of(account)));
            inputs.add(gson.toJsonTree(proxy));
        }
        json.add("inbounds", inputs);
        return json.toString();
    }

    private static XrayCore create(String json, VpnService service, XrayTunFileDescriptor tunnel) {
        return XrayCore.Companion.create(json, service, tunnel, false, XrayTunRuntimeProfile.Mobile,
                null, XrayDnsBootstrapMode.System, null, null, null, null, XrayGeodataSearchPolicy.Exclusive,
                VlessProfile.MTU, 2);
    }

    static boolean validate(String source) {
        try (var trial = create(profile(source, 0, null), null, null)) {
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    synchronized boolean observe(int[] delays) {
        if (core == null) return false;
        java.util.Arrays.fill(delays, -1);
        try {
            for (var node : core.outboundHealthSnapshot().getOutbounds()) {
                if (!node.getTag().matches("node-[0-7]")) continue;
                int index = Integer.parseInt(node.getTag().substring(5));
                if (index < delays.length && node.getState() == XrayOutboundHealthState.Healthy && node.getDelayMs() != null) {
                    delays[index] = node.getDelayMs().intValue();
                }
            }
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static int probeNode(Map<String, Object> node) {
        var source = VlessProfile.config(List.of(node), "best");
        try (var trial = create(profile(source, 0, null), null, null)) {
            trial.start();
            var result = trial.probeOutboundUrl(VlessProfile.CHECK_URL, 10000, "node-0");
            return result.isReachable() ? result.getDelayMs().intValue() : -1;
        } catch (XrayCoreException | IllegalArgumentException invalid) {
            return -2;
        }
    }

    static boolean probe(List<Map<String, Object>> nodes, int[] delays) {
        if (nodes.isEmpty() || nodes.size() > 8 || nodes.size() != delays.length) return false;
        var workers = Executors.newFixedThreadPool(nodes.size());
        try {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (var node : nodes) jobs.add(workers.submit(() -> probeNode(node)));
            for (int index = 0; index < delays.length; index++) delays[index] = jobs.get(index).get();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException | RuntimeException | LinkageError unavailable) {
            return false;
        } finally {
            workers.shutdownNow();
        }
    }

    private void start(String source) {
        var tunnel = new XrayTunFileDescriptor(descriptor, XrayTunFdPacketFormat.RawIp, XrayTunFdClosePolicy.Borrowed);
        var candidate = create(profile(source, port, password), service, tunnel);
        try {
            candidate.start();
            core = candidate;
            config = source;
        } finally {
            if (core != candidate) candidate.close();
        }
    }

    synchronized boolean replace(String next) {
        if (core == null) return false;
        close();
        try {
            start(next);
            return true;
        } catch (RuntimeException | LinkageError failed) {
            try { start(config); }
            catch (RuntimeException | LinkageError lost) { service.shutdown(); }
            return false;
        }
    }

    String trace() throws IOException {
        var proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port));
        var client = new OkHttpClient.Builder().proxy(proxy).followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(10, TimeUnit.SECONDS).proxyAuthenticator((route, response) -> {
                    if (response.request().header("Proxy-Authorization") != null) return null;
                    return response.request().newBuilder().header("Proxy-Authorization", Credentials.basic("neron", password)).build();
                }).build();
        var request = new Request.Builder().url(ExitIp.TRACE_URL).header("Connection", "close").build();
        try (var response = client.newCall(request).execute()) {
            if (response.code() != 200 || response.body() == null) throw new IOException();
            var data = response.body().byteStream().readNBytes(4097);
            if (data.length > 4096) throw new IOException();
            return new String(data, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Override public synchronized void close() {
        if (core != null) core.close();
        core = null;
    }
}
