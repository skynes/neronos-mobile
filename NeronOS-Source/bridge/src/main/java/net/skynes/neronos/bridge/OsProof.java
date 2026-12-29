package net.skynes.neronos.bridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.Base64;
import java.util.regex.Pattern;

/** The only messages the system enrollment key may sign. Field order is part of protocol v1. */
public final class OsProof {
    private static final String UUID = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    private static final Pattern DEVICE = Pattern.compile("os-v1:" + UUID);
    private static final Pattern BINDING = Pattern.compile(UUID);
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern SERIAL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:+-]{0,127}");
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}");
    private final KeyPair keys;

    public OsProof(KeyPair keys) {
        if (!(keys.getPublic() instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() != 3072
                || !RSAKeyGenParameterSpec.F4.equals(rsa.getPublicExponent())) throw new IllegalArgumentException();
        this.keys = keys;
    }

    private static String checked(Pattern pattern, String value) {
        if (value == null || !pattern.matcher(value).matches()) throw new IllegalArgumentException();
        return value;
    }

    private static String binding(String value) {
        return value == null ? null : checked(BINDING, value);
    }

    public byte[] registration(String challenge, String serial, String version) throws GeneralSecurityException {
        if ("unknown".equalsIgnoreCase(serial)) throw new IllegalArgumentException();
        return request("register", "challenge", checked(CHALLENGE, challenge),
                "serial", checked(SERIAL, serial),
                "publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()),
                "appVersion", checked(VERSION, version));
    }

    public byte[] status(String challenge, String device) throws GeneralSecurityException {
        return request("status", "challenge", checked(CHALLENGE, challenge), "deviceId", checked(DEVICE, device));
    }

    public byte[] profile(String challenge, String device, String current, String name) throws GeneralSecurityException {
        if (!BridgePolicy.validDeviceName(name)) throw new IllegalArgumentException();
        return request("status", "challenge", checked(CHALLENGE, challenge), "deviceId", checked(DEVICE, device),
                "bindingId", checked(BINDING, current), "name64", Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8)));
    }

    public byte[] start(String challenge, String device, String current) throws GeneralSecurityException {
        return request("start", "challenge", checked(CHALLENGE, challenge), "deviceId", checked(DEVICE, device),
                "bindingId", binding(current));
    }

    public byte[] bind(String challenge, String device, String current, String code) throws GeneralSecurityException {
        return request("bind", "challenge", checked(CHALLENGE, challenge), "deviceId", checked(DEVICE, device),
                "bindingId", binding(current), "code", checked(CHALLENGE, code));
    }

    public byte[] worker(String challenge, String device, String current) throws GeneralSecurityException {
        return request("worker", "challenge", checked(CHALLENGE, challenge), "deviceId", checked(DEVICE, device),
                "bindingId", checked(BINDING, current));
    }

    public byte[] logout(String device, String current) throws GeneralSecurityException {
        return request("logout", "deviceId", checked(DEVICE, device), "bindingId", checked(BINDING, current));
    }

    private byte[] request(String action, String... fields) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keys.getPrivate());
        signer.update(("neron-os-v1\n" + action).getBytes(StandardCharsets.US_ASCII));
        // All values have a closed ASCII alphabet. No untrusted field names, quotes, slashes
        // requiring escaping, control characters or newline delimiters can enter a signed field.
        StringBuilder json = new StringBuilder("{\"version\":1");
        for (int i = 0; i < fields.length; i += 2) {
            String value = fields[i + 1];
            signer.update((byte) '\n');
            json.append(",\"").append(fields[i]).append("\":");
            if (value == null) {
                json.append("null");
            } else {
                signer.update(value.getBytes(StandardCharsets.US_ASCII));
                json.append('"').append(value).append('"');
            }
        }
        String signature = Base64.getEncoder().encodeToString(signer.sign());
        return json.append(",\"signature\":\"").append(signature).append("\"}").toString()
                .getBytes(StandardCharsets.UTF_8);
    }
}
