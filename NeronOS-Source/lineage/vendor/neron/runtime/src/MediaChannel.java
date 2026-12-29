package net.skynes.neronos.runtime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

/** Single boot, single response. Construct only inside the broker from local enrollment.
 * The console never chooses the scope, key, image, lifetime or bytes to sign. */
final class MediaChannel {
    record Scope(String owner, String agent, String device, String binding, String lease,
                 long generation, String guest, String plan) {
        Scope {
            for (String id : new String[]{owner, agent, device, binding, lease})
                if (id == null || !id.matches("[a-zA-Z0-9:_-]{1,128}")) throw new IllegalArgumentException();
            if (generation < 1 || !guest.matches("[a-f0-9]{64}") || !plan.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException();
        }
    }
    private static final String PREFIX = "NERON_MEDIA_CHALLENGE ";
    private static final String PROFILE = "neron.guest.offline.v1\nphone-vm\n" + RuntimeInputs.STACK + "\n180\n";
    private final Scope approved;
    private final Supplier<Scope> current;
    private final PrivateKey key;
    private final LongSupplier clock;
    private final long issued, expires;
    private final AtomicBoolean used = new AtomicBoolean();
    private volatile boolean revoked;

    MediaChannel(Scope approved, Supplier<Scope> current, PrivateKey key, LongSupplier clock, long expires) {
        this.approved = approved;
        this.current = current;
        this.key = key;
        this.clock = clock;
        this.issued = clock.getAsLong();
        this.expires = expires;
        if (issued < 0 || expires <= issued || !valid()) throw new SecurityException("inactive lease");
    }

    boolean valid() {
        long now = clock.getAsLong();
        return !revoked && now >= issued && now < expires && approved.equals(current.get());
    }
    void revoke() { revoked = true; }
    String guestDigest() { return approved.guest(); }

    private void answer(String line, OutputStream out) throws Exception {
        if (!line.startsWith(PREFIX) || !line.substring(PREFIX.length()).matches("[a-f0-9]{64}") || !valid())
            throw new SecurityException("invalid challenge");
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update((PROFILE + line.substring(PREFIX.length())).getBytes(StandardCharsets.US_ASCII));
        byte[] proof = signer.sign();
        if (proof.length != 64 || !valid() || clock.getAsLong() - issued >= 60000) throw new SecurityException("expired");
        out.write((HexFormat.of().formatHex(proof) + "\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    // Untrusted console traffic is bounded and never logged. Only kmsg status lines
    // may carry a kernel timestamp; challenges must start at the first column.
    private static void read(InputStream in, BlockingQueue<String> events) {
        StringBuilder line = new StringBuilder();
        try {
            for (int n = 0; n < (2 << 20); n++) {
                int ch = in.read();
                if (ch < 0) break;
                if (ch != '\n') {
                    if (line.length() >= 8192) break;
                    line.append((char)ch);
                    continue;
                }
                String value = line.toString().replaceFirst("\\r+$", "");
                line.setLength(0);
                if (!value.startsWith(PREFIX)) value = value.replaceFirst("^\\[ *[0-9]+\\.[0-9]+\\] +(?=NERON_MEDIA_[A-Z_]+$)", "");
                if (value.startsWith("NERON_MEDIA_") && !events.offer(value)) break;
            }
        } catch (IOException ignored) { /* fail closed below */ }
        finally { if (!events.offer("EOF")) { events.clear(); events.offer("EOF"); } }
    }

    void run(InputStream in, OutputStream out, BooleanSupplier safe, Runnable ready) throws Exception {
        if (!used.compareAndSet(false, true) || !valid() || !safe.getAsBoolean()) throw new SecurityException();
        var events = new ArrayBlockingQueue<String>(16);
        Thread reader = new Thread(() -> read(new BufferedInputStream(in), events), "media-console");
        reader.setDaemon(true);
        reader.start();
        int phase = 0;
        long authorized = -1, stopping = -1;
        try {
            for (;;) {
                long now = clock.getAsLong();
                if (phase == 0 && now - issued >= 60000) throw new IOException("guest challenge timeout");
                if (stopping < 0 && (!valid() || !safe.getAsBoolean() || (phase > 0 && now - authorized >= 180000))) {
                    if (phase == 0) throw new SecurityException("revoked");
                    stopping = now;
                    out.write('\n'); out.flush();
                }
                if (stopping >= 0 && now - stopping >= 22000) throw new IOException("guest stop timeout");
                String line = events.poll(100, TimeUnit.MILLISECONDS);
                if (line == null) continue;
                if (phase == 0 && safe.getAsBoolean()) {
                    answer(line, out);
                    authorized = clock.getAsLong();
                    phase = 1;
                } else if (phase == 1 && line.equals("NERON_MEDIA_ENGINE_READY")) {
                    phase = 2;
                } else if (phase == 2 && line.equals("NERON_MEDIA_SERVICES_READY")) {
                    phase = 3;
                    if (stopping < 0 && valid() && safe.getAsBoolean()) ready.run();
                } else if (phase == 3 && (stopping >= 0 || clock.getAsLong() - authorized >= 180000) && line.equals("NERON_MEDIA_STOPPED")) {
                    return;
                } else throw new IOException("unexpected guest state");
            }
        } finally { revoke(); }
    }
}
