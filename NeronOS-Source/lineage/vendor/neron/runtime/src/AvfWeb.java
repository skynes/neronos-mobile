package net.skynes.neronos.runtime;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

final class AvfWeb {
    static final long PORT = 47919L;
    private static final String INDEX = "8e0a596a9f5dfc6ab91b9b3a09de90fd574cb77d3d22251fc5e35e572a1c66a5";
    private static final String DEFAULTS = "2415404a41491940998bc8a5eed67d3d73070b8db0869e150ae52073c2a1ef35";

    interface Link extends Closeable {
        InputStream request(int selector) throws IOException;
    }

    interface Dialer { Link open() throws Exception; }

    private final Dialer dialer;
    private final BooleanSupplier live;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicReference<Link> active = new AtomicReference<>();

    private AvfWeb(Dialer dialer, BooleanSupplier live) {
        this.dialer = dialer;
        this.live = live;
    }

    private void check() throws IOException {
        if (cancelled.get() || !live.getAsBoolean()) throw new IOException("media lease ended");
    }

    private void disconnect() throws IOException {
        Link link = active.getAndSet(null);
        if (link != null) link.close();
    }

    private void verify(int selector, int limit, String digest) throws Exception {
        check();
        Link link = dialer.open();
        active.set(link);
        try {
            check();
            var input = new DataInputStream(link.request(selector));
            int length = input.readInt();
            if (length < 1 || length > limit) throw new IOException("invalid probe length");
            byte[] body = new byte[length];
            input.readFully(body);
            if (input.read() != -1) throw new IOException("trailing probe data");
            check();
            if (digest != null) {
                if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)).equals(digest))
                    throw new IOException("unexpected web asset");
            } else if (!new String(body, StandardCharsets.US_ASCII).matches("MatriX\\.152(?:\\r?\\n)?")) {
                throw new IOException("unexpected service reply");
            }
        } finally { disconnect(); }
    }

    static boolean probe(Dialer dialer, BooleanSupplier live) {
        var session = new AvfWeb(dialer, live);
        long start = System.nanoTime();
        var task = new FutureTask<Void>(() -> {
            session.verify('1', 6208, INDEX);
            session.verify('2', 5386, DEFAULTS);
            session.verify('3', 64, null);
            return null;
        });
        var worker = new Thread(task, "avf-web-probe");
        worker.setDaemon(true);
        worker.start();
        try {
            while (live.getAsBoolean() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4)) {
                try {
                    task.get(50, TimeUnit.MILLISECONDS);
                    return live.getAsBoolean() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4);
                } catch (TimeoutException pending) { continue; }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException failed) {
            return false;
        } finally {
            session.cancelled.set(true);
            task.cancel(true);
            try { session.disconnect(); } catch (IOException ignored) {}
        }
        return false;
    }
}
