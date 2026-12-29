package net.skynes.neronos.runtime;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.HexFormat;

/** Per-Android-user broker identity. The private key must never leave AndroidKeyStore. */
final class BrokerIdentity {
    private static volatile long epoch;
    static long epoch() { return epoch; }
    private static final String ALIAS = "neron.media.offline.v1";
    private static final String STORE = "AndroidKeyStore";
    private static KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance(STORE);
        ks.load(null);
        return ks;
    }
    static synchronized KeyPair enroll() throws Exception {
        if (!store().containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", STORE);
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("ed25519"))
                    .setDigests(KeyProperties.DIGEST_NONE).setUnlockedDeviceRequired(true).build());
            generator.generateKeyPair();
        }
        return load();
    }
    static synchronized KeyPair load() throws Exception {
        var ks = store();
        var entry = (KeyStore.PrivateKeyEntry)ks.getEntry(ALIAS,null);
        if (entry == null) throw new GeneralSecurityException("not enrolled");
        var pair = new KeyPair(entry.getCertificate().getPublicKey(),entry.getPrivateKey());
        if (pair.getPrivate().getEncoded()!=null) throw new GeneralSecurityException("exportable key");
        int level = level(pair);
        if (level != KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT && level != KeyProperties.SECURITY_LEVEL_STRONGBOX)
            throw new GeneralSecurityException("hardware required");
        publicHex(pair);
        return pair;
    }
    static int level(KeyPair pair) throws Exception {
        var factory = KeyFactory.getInstance("EC", STORE);
        return factory.getKeySpec(pair.getPrivate(), KeyInfo.class).getSecurityLevel();
    }
    static String publicHex(KeyPair pair) throws GeneralSecurityException {
        String spki = HexFormat.of().formatHex(pair.getPublic().getEncoded());
        if (!spki.matches("302a300506032b6570032100[a-f0-9]{64}")) throw new GeneralSecurityException("not Ed25519");
        return spki.substring(24);
    }
    static synchronized void revoke() throws Exception { epoch++; store().deleteEntry(ALIAS); }
}

