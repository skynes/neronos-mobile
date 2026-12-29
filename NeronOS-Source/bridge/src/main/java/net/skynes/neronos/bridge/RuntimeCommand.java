package net.skynes.neronos.bridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.Base64;
import java.util.Objects;

/** Single-use broker challenge. Authority and scope must come from local enrollment. */
public final class RuntimeCommand {
    private static final long TTL = 30_000;
    public record Scope(String owner, String agent, String device, String runtime, String service,
                        String generation, String lease, String guest, String plan) {
        public Scope {
            for (String id : new String[]{owner, agent, device, runtime, service, lease}) {
                if (!id.matches("[a-zA-Z0-9:_-]{1,128}")) throw new IllegalArgumentException();
            }
            if (!generation.matches("[1-9][0-9]{0,14}") || !guest.matches("[a-f0-9]{64}")
                    || !plan.matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
        }
        public byte[] message(String operation, String nonce) {
            if (!("runtime.check".equals(operation) || "runtime.status".equals(operation)
                    || "runtime.stop".equals(operation)) || !nonce.matches("[A-Za-z0-9_-]{43}")) {
                throw new IllegalArgumentException();
            }
            return String.join("\n", "neron.runtime.control.v1", operation, owner, agent, device,
                    runtime, service, generation, lease, guest, plan, nonce, Long.toString(TTL))
                    .getBytes(StandardCharsets.US_ASCII);
        }
    }

    private final PublicKey manager;
    private final Scope scope;
    private final String nonce;
    private final byte[] message;
    private final long issued;
    private boolean closed;

    public RuntimeCommand(PublicKey manager, Scope scope, String operation, long elapsedMs) {
        if (elapsedMs < 0) throw new IllegalArgumentException();
        this.manager = Objects.requireNonNull(manager);
        this.scope = scope;
        issued = elapsedMs;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        message = scope.message(operation, nonce);
    }

    public String nonce() { return nonce; }
    public synchronized void revoke() { closed = true; }
    public synchronized boolean consume(Scope current, long now, byte[] proof) {
        if (closed) return false;
        closed = true;
        if (now < issued || now - issued >= TTL || !scope.equals(current)
                || proof == null || proof.length != 64) return false;
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(manager);
            verifier.update(message);
            return verifier.verify(proof);
        } catch (GeneralSecurityException | RuntimeException invalid) { return false; }
    }
}
