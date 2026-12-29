package net.skynes.neronos.runtime;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** One offline launch, issued and consumed in the broker process. Never deserialize a
 * Binding from an IPC request: it is the broker's own live, owner-approved enrollment. */
final class MediaAdmission {
    static final String PLAN = "f96f0a807598654c7c5f60372de35074c29a934e442abfafd68ac5246c532aa7";
    static final int RAM = 3072;
    private static final AtomicReference<Ticket> slot = new AtomicReference<>();
    record Binding(MediaChannel.Scope scope, int workerUid, PublicKey workerKey, long expires, long keyEpoch) {
        Binding {
            Objects.requireNonNull(workerKey);
            if (workerUid < 10000 || workerUid >= 100000 || expires <= 0 || keyEpoch < 0
                    || !RuntimeInputs.TEMPLATE.equals(scope.guest()) || !PLAN.equals(scope.plan()))
                throw new IllegalArgumentException("invalid offline enrollment");
        }
    }
    /** Never persisted or populated from a Parcel. Only an in-process, independently verified
     * approval may install a lease. A delayed close must not revoke its replacement. */
    static final class Enrollment implements Supplier<Binding> {
        private final LongSupplier clock, epoch;
        private Binding active;
        private long latest;
        synchronized long nextGeneration() { return Math.incrementExact(latest); }
        Enrollment(LongSupplier clock, LongSupplier epoch) { this.clock = clock; this.epoch = epoch; }
        synchronized AutoCloseable approve(Binding verified) {
            if (verified.scope().generation() <= latest || verified.expires() <= clock.getAsLong()
                    || verified.keyEpoch() != epoch.getAsLong()) throw new SecurityException("stale grant");
            latest = verified.scope().generation();
            active = verified;
            return () -> { synchronized (this) { if (active == verified) revoke(); } };
        }
        @Override public synchronized Binding get() {
            if (active != null && (clock.getAsLong() >= active.expires() || active.keyEpoch() != epoch.getAsLong())) revoke();
            return active;
        }
        synchronized void revoke() { active = null; }
    }
    record Resources(long available, long threshold, long disk, int battery, boolean charging,
                     int thermal, boolean low, boolean saving, int cpus) {
        // MiB. Once the VM starts, its RAM is already reflected in available memory.
        boolean fits(boolean staged, boolean running) {
            if (low || saving || thermal < 0 || thermal >= 2 || battery < (charging ? 15 : 30)
                    || battery > 100 || cpus < 2 || threshold < 0 || available < 0) return false;
            return disk >= 1024 + (staged ? 0 : 560)
                    && available - Math.max(1024L,threshold) >= 768 + (running ? 0 : RAM);
        }
    }

    private final Binding bound;
    private final Supplier<Binding> local;
    private final LongSupplier clock;
    private final long issued;
    private final byte[] challenge;
    private final AtomicBoolean spent = new AtomicBoolean();
    private volatile boolean revoked;

    MediaAdmission(Supplier<Binding> local, LongSupplier clock, int callingUid) {
        this.local = local;
        this.clock = clock;
        issued = clock.getAsLong();
        bound = local.get();
        if (bound == null || bound.workerUid()!=callingUid || issued < 0 || issued >= bound.expires())
            throw new SecurityException("worker not enrolled");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        var s = bound.scope();
        challenge = String.join("\n", "neron.media.start.v1", "phone-vm", "offline", s.owner(), s.agent(),
                s.device(), s.binding(), s.lease(), Long.toString(s.generation()), s.guest(), s.plan(),
                Integer.toString(callingUid), Long.toString(bound.expires()), Long.toString(bound.keyEpoch()),
                Integer.toString(RAM), "180", "30000", HexFormat.of().formatHex(nonce)).getBytes(StandardCharsets.US_ASCII);
    }
    byte[] message() { return challenge.clone(); }
    boolean pending() { return !spent.get() && valid(true); }
    boolean authorized() { return valid(false); }
    void revoke() { revoked = true; }
    private boolean valid(boolean starting) {
        long now = clock.getAsLong();
        if (revoked || now < issued || now >= bound.expires() || (starting && now-issued >= 30000)
                || !bound.equals(local.get())) { revoke(); return false; }
        return !revoked;
    }
    Ticket consume(int callingUid, byte[] proof, Supplier<Resources> snapshot) throws GeneralSecurityException {
        if (!spent.compareAndSet(false,true) || callingUid!=bound.workerUid() || proof==null
                || proof.length!=64 || !valid(true)) throw new SecurityException("invalid launch");
        Signature verify = Signature.getInstance("Ed25519");
        verify.initVerify(bound.workerKey());
        verify.update(challenge);
        if (!verify.verify(proof)) throw new SecurityException("foreign worker");
        Ticket ticket = new Ticket();
        if (!slot.compareAndSet(null,ticket)) throw new IllegalStateException("device quota");
        try {
            if (!snapshot.get().fits(false,false)) throw new IllegalStateException("resource budget");
            if (!valid(true)) throw new SecurityException("stale enrollment");
            return ticket;
        } catch (RuntimeException | Error failure) { ticket.close(); throw failure; }
    }
    final class Ticket implements AutoCloseable {
        private Ticket() {}
        MediaChannel.Scope current() { return slot.get()==this && authorized() ? bound.scope() : null; }
        long expires() { return bound.expires(); }
        long keyEpoch() { return bound.keyEpoch(); }
        @Override public void close() { revoke(); slot.compareAndSet(this,null); }
    }
}
