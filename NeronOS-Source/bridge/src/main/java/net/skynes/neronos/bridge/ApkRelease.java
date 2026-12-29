package net.skynes.neronos.bridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public record ApkRelease(String name, long version, long size, String digest, String certificate, String channel) {
    public static ApkRelease trusted(byte[] bytes, String device, String host, String incremental,
                                     int protocol, long client, long system) throws GeneralSecurityException {
        byte[] issuer = Base64.getDecoder().decode("MCowBQYDK2VwAyEAWy7Q2Tt3DfwgT4iMhDXBivkiktyoQbm5sog0PW2jr6w=");
        return verify(bytes, issuer, System.currentTimeMillis() / 1000, device, host, incremental, protocol, client, system);
    }

    public static ApkRelease verify(byte[] bytes, byte[] issuer, long now, String device, String host,
                                    String incremental, int protocol, long client, long system)
            throws GeneralSecurityException {
        if (bytes.length > 1024) throw new SecurityException();
        String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (lines.length != 2 || !lines[1].matches("[A-Za-z0-9+/]{86}==")) throw new SecurityException();
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(issuer)));
        verifier.update(lines[0].getBytes(StandardCharsets.US_ASCII));
        if (!verifier.verify(Base64.getDecoder().decode(lines[1]))) throw new SecurityException();
        var fields = lines[0].split(" ", -1);
        if (fields.length != 14 || !fields[0].equals("neron-apk-v2") || !fields[1].equals(device)
                || !(fields[13].equals("stable") || fields[13].equals("beta"))
                || !fields[2].equals(host) || !fields[3].equals(incremental) || protocol != BridgeV2.PROTOCOL
                || !fields[4].equals(Integer.toString(protocol)) || !fields[6].equals(Long.toString(client))
                || !fields[7].equals(Long.toString(system)) || !fields[8].matches("[1-9][0-9]{0,9}")
                || !fields[9].matches("[1-9][0-9]{0,8}") || !fields[10].matches("[a-f0-9]{64}")
                || !fields[11].matches("[a-f0-9]{64}") || !fields[12].matches("[1-9][0-9]{9}")) throw new SecurityException();
        long installed = switch (fields[5]) {
            case BridgePolicy.CLIENT -> client;
            case BridgePolicy.SYSTEM -> system;
            default -> throw new SecurityException();
        };
        long expires = Long.parseLong(fields[12]);
        long target = Long.parseLong(fields[8]);
        long size = Long.parseLong(fields[9]);
        if (expires <= now || expires > now + 86400 || target <= installed || target > Integer.MAX_VALUE
                || size > 512L * 1024 * 1024)
            throw new SecurityException();
        return new ApkRelease(fields[5], target, size, fields[10], fields[11], fields[13]);
    }
}
