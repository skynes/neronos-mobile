package net.skynes.neronos.runtime;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.function.LongSupplier;

/** Only a locally pinned issuer can turn a fresh broker offer into one personal launch. */
final class MediaLease {
    private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String HEX = "[0-9a-f]{64}";
    private final MediaAdmission.Enrollment grants;
    private final LongSupplier clock, epoch;
    private final String broker;
    private final PublicKey issuer;
    private final long enrolledEpoch;
    private Offer pending;
    private record Offer(String text, int uid, long start, long epoch, long generation, long expires) {}

    MediaLease(MediaAdmission.Enrollment grants, LongSupplier clock, LongSupplier epoch, String broker, String issuer)
            throws GeneralSecurityException {
        if (!broker.matches(HEX) || broker.equals(issuer)) throw new SecurityException();
        this.grants = grants;
        this.clock = clock;
        this.epoch = epoch;
        this.broker = broker;
        enrolledEpoch = epoch.getAsLong();
        this.issuer = key(issuer);
    }
    private static PublicKey key(String raw) throws GeneralSecurityException {
        if (!raw.matches(HEX) || raw.equals("0".repeat(64))) throw new SecurityException();
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(
                HexFormat.of().parseHex("302a300506032b6570032100" + raw)));
    }
    synchronized byte[] offer(int uid) {
        if (uid < 10000 || uid >= 100000 || epoch.getAsLong() != enrolledEpoch || grants.get() != null) throw new SecurityException();
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        long now = clock.getAsLong(), identity = enrolledEpoch, generation = grants.nextGeneration();
        long expires = Math.addExact(now, 240000);
        String text = String.join("\n","neron.media.lease.v1","phone-vm","offline","3072","180",
                RuntimeInputs.TEMPLATE,MediaAdmission.PLAN,Integer.toString(uid),Long.toString(identity),
                Long.toString(generation),Long.toString(expires),broker,HexFormat.of().formatHex(nonce));
        pending = new Offer(text,uid,now,identity,generation,expires);
        return text.getBytes(StandardCharsets.US_ASCII);
    }
    synchronized void accept(int uid, byte[] body, byte[] signature) {
        var offer = pending;
        pending = null; // even malformed or rejected signatures cannot be retried
        long now = clock.getAsLong();
        if (offer == null || uid != offer.uid || now < offer.start || now - offer.start >= 30000
                || epoch.getAsLong() != offer.epoch || body == null || body.length > 900
                || signature == null || signature.length != 64) throw new SecurityException();
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(issuer);
            verifier.update(body);
            if (!verifier.verify(signature)) throw new SecurityException();
            String signed = new String(body,StandardCharsets.US_ASCII);
            if (!signed.startsWith(offer.text + "\n")) throw new SecurityException();
            String[] parts = signed.substring(offer.text.length()+1).split("\n",-1);
            if (parts.length != 6 || !parts[0].matches(HEX) || !parts[1].matches(HEX)
                    || !parts[2].matches("os-v1:" + UUID) || !parts[3].matches(UUID) || !parts[4].matches(UUID)
                    || parts[5].equals(broker)) throw new SecurityException();
            var worker = key(parts[5]);
            if (worker.equals(issuer)) throw new SecurityException();
            var scope = new MediaChannel.Scope(parts[0],parts[1],parts[2],parts[3],parts[4],
                    offer.generation,RuntimeInputs.TEMPLATE,MediaAdmission.PLAN);
            grants.approve(new MediaAdmission.Binding(scope,uid,worker,offer.expires,offer.epoch));
        } catch (GeneralSecurityException invalid) { throw new SecurityException(); }
    }
    synchronized void revoke() { pending = null; grants.revoke(); }
}
