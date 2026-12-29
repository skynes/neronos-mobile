package com.f2p.neron.classes.device;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SystemClock;

import net.skynes.neronos.bridge.MediaWorker;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Fixed offline profile only. The broker rechecks both digests while staging the descriptors. */
final class OsMediaLaunch implements ServiceConnection {
    private static final java.util.concurrent.ScheduledExecutorService WATCH = Executors.newSingleThreadScheduledExecutor();
    private final CompletableFuture<IBinder> connected = new CompletableFuture<>();
    private final Context app;
    private final MediaWorker.Lifetime.Request request;
    private final BooleanSupplier allowed;
    private final Consumer<String> report;
    private boolean bound, ready;
    private long startupDeadline;
    private long stopDeadline;

    static boolean available(Context app) {
        return !OsPlatform.LOCAL && new MediaPack(app).installed() && MediaWorker.installed(app);
    }

    OsMediaLaunch(Context app, MediaWorker.Lifetime.Request request, BooleanSupplier allowed, Consumer<String> report) {
        this.app = app;
        this.request = request;
        this.allowed = allowed;
        this.report = report;
    }

    private boolean active() { return request.current() && allowed.getAsBoolean(); }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) { connected.complete(binder); }
    @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onServiceDisconnected(ComponentName name) {
        request.close();
        connected.completeExceptionally(new IOException());
    }

    // Enrollment, ticket and cache access stay serialized with the normal Worker poll.
    void start(OsRegistration.State linked, OsRegistration.Proposal step) {
        boolean claimed = false;
        try {
            OsPlatform.requireReady(app, this::active);
            if (!available(app) || !step.live()) throw new SecurityException();
            var client = OsPlatform.client(app, this::active);
            client.claim(linked, step);
            claimed = true;
            startupDeadline = SystemClock.elapsedRealtime() + 80000;
            bound = MediaWorker.bind(app, this);
            if (!bound) throw new IOException();
            IBinder binder = connected.get(4, TimeUnit.SECONDS);
            var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var encoded = HexFormat.of().formatHex(key.getPublic().getEncoded());
            if (!encoded.matches("302a300506032b6570032100[0-9a-f]{64}")) throw new SecurityException();
            MediaWorker worker;
            var pack = new MediaPack(app);
            try (var kernel = pack.open(MediaPack.Part.KERNEL); var image = pack.open(MediaPack.Part.IMAGE)) {
                OsPlatform.requireReady(app, this::active);
                var review = client.prepareMedia(linked, step, MediaWorker.offer(binder), encoded.substring(24));
                var signature = client.issueMedia(linked, step, request, review);
                try {
                    OsPlatform.requireReady(app, this::active);
                    worker = request.connect(binder, review, signature);
                } finally { Arrays.fill(signature, (byte) 0); }
                worker.start(() -> active() && request.active(review) ? review.grant : null, key.getPrivate(), kernel, image);
            }
            WATCH.execute(() -> observe(worker));
        } catch (Exception failure) {
            close();
            report.accept(claimed ? "failed" : "denied");
        }
    }

    private void observe(MediaWorker worker) {
        try {
            OsPlatform.requireReady(app, this::active);
            long now = SystemClock.elapsedRealtime();
            if (request.stopping() && stopDeadline == 0) {
                stopDeadline = now + 30000;
                worker.close();
            }
            if (stopDeadline != 0 ? now >= stopDeadline : !ready && now >= startupDeadline) throw new IOException();
            switch (worker.status()) {
                case READY -> {
                    if (!ready && !request.stopping() && active()) {
                        ready = true;
                        report.accept("done");
                    }
                }
                case PREPARING -> { }
                case STOPPING -> { if (stopDeadline == 0) stopDeadline = now + 30000; }
                case STOPPED -> { close(); report.accept("stopped"); return; }
                default -> { close(); report.accept("failed"); return; }
            }
            WATCH.schedule(() -> observe(worker), 1, TimeUnit.SECONDS);
        } catch (Exception stopped) {
            close();
            report.accept(ready || request.stopping() ? "unknown" : "failed");
        }
    }

    private void close() {
        request.close();
        if (bound) {
            bound = false;
            try { app.unbindService(this); } catch (IllegalArgumentException disconnected) { /* gone */ }
        }
    }
}
