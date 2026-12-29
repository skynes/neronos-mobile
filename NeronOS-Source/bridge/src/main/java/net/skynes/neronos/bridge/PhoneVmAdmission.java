package net.skynes.neronos.bridge;

import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.Base64;
import java.util.Objects;

/** One broker-owned challenge. No IPC, VM creation or caller-supplied public key. */
public final class PhoneVmAdmission {
    private static final long TTL_MS = 60_000;

    /** Local, approved plan identity. Digest covers normalized Compose, OCI pins, quotas and grants. */
    public record Plan(String owner, String agent, String device, String binding,
                       String guestSha256, String planSha256) {
        public Plan {
            for (String id : new String[]{owner, agent, device, binding}) {
                if (id == null || !id.matches("[a-zA-Z0-9:_-]{1,128}")) throw new IllegalArgumentException();
            }
            for (String digest : new String[]{guestSha256, planSha256}) {
                if (digest == null || !digest.matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
            }
        }
    }

    private final PublicKey manager;
    private final Plan approved;
    private final long issued;
    private final String challenge;
    private boolean closed;
    private boolean revoked;

    public record LocalState(Plan plan, int capabilities, long elapsedMs) {}

    /** Inputs come from local enrollment and a monotonic clock, never from the agent. */
    public PhoneVmAdmission(PublicKey trustedManager, Plan approved, long elapsedMs) {
        if (elapsedMs < 0) throw new IllegalArgumentException();
        this.manager = Objects.requireNonNull(trustedManager);
        this.approved = Objects.requireNonNull(approved);
        issued = elapsedMs;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    public byte[] message() {
        return String.join("\n", "neron.phone-vm.start.v1", approved.owner(), approved.agent(),
                approved.device(), approved.binding(), approved.guestSha256(), approved.planSha256(),
                challenge, Long.toString(TTL_MS)).getBytes(StandardCharsets.US_ASCII);
    }

    public synchronized void revoke() { closed = true; revoked = true; }

    private boolean valid(LocalState state) {
        return state != null && approved.equals(state.plan())
                && PhoneVmCapabilities.hasCustomLinuxPrerequisites(state.capabilities())
                && state.elapsedMs() >= issued && state.elapsedMs() - issued < TTL_MS;
    }

    private static boolean matches(InputStream stream, int limit, String expected, OutputStream copy)
            throws IOException, GeneralSecurityException {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        byte[] chunk = new byte[65536];
        int total = 0;
        for (;;) {
            int count = stream.read(chunk, 0, Math.min(chunk.length, limit - total + 1));
            if (count == -1) break;
            if (count <= 0 || count > limit - total) return false;
            hash.update(chunk, 0, count);
            if (copy != null) copy.write(chunk, 0, count);
            total += count;
        }
        if (total == 0) return false;
        StringBuilder hex = new StringBuilder(64);
        for (byte value : hash.digest()) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return expected.contentEquals(hex);
    }

    interface Handoff {
        void seal() throws IOException;
        void deliver() throws IOException;
    }

    /** Decision-only probe. Launchers must use PhoneVmInputs, not reopen these streams. */
    public boolean consume(Supplier<LocalState> local, InputStream guest, InputStream plan, byte[] signature) {
        return consume(local, guest, plan, signature, null, null, null);
    }

    boolean consume(Supplier<LocalState> local, InputStream guest, InputStream plan, byte[] signature,
                    OutputStream guestCopy, OutputStream planCopy, Handoff handoff) {
        synchronized (this) {
            if (closed) return false;
            closed = true;
        }
        if (signature == null || signature.length != 64 || guest == null || plan == null) return false;
        try {
            LocalState before = local.get();
            if (!valid(before)) return false;
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(manager);
            verifier.update(message());
            if (!verifier.verify(signature) || !matches(plan, 1 << 20, approved.planSha256(), planCopy)
                    || !matches(guest, 320 << 20, approved.guestSha256(), guestCopy)) return false;
            if (handoff != null) handoff.seal();
            synchronized (this) {
                LocalState after = local.get();
                if (revoked || !valid(after) || after.elapsedMs() < before.elapsedMs()) return false;
                if (handoff != null) handoff.deliver();
                return true;
            }
        } catch (GeneralSecurityException | IOException | RuntimeException unavailable) {
            return false;
        }
    }
}
