package com.f2p.neron.classes.device;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

final class NeronAuth {
    static final String PROOF = "neron_auth_v1";
    private static final String STORE = "AndroidKeyStore";
    private static final String ALGORITHM = "SHA256withECDSA";

    static Signature begin() throws Exception {
        var generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE);
        generator.initialize(new KeyGenParameterSpec.Builder(PROOF, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true).build());
        var signer = Signature.getInstance(ALGORITHM);
        signer.initSign(generator.generateKeyPair().getPrivate());
        return signer;
    }

    private static byte[] challenge(String grant) {
        return (PROOF + ":" + grant).getBytes(StandardCharsets.UTF_8);
    }

    static String sign(Signature signer, String grant) throws Exception {
        signer.update(challenge(grant));
        return Base64.encodeToString(signer.sign(), Base64.NO_WRAP);
    }

    private static boolean verified(String proof, String grant) {
        if (proof == null || grant == null) return false;
        try {
            var store = KeyStore.getInstance(STORE);
            store.load(null);
            var verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(store.getCertificate(PROOF).getPublicKey());
            verifier.update(challenge(grant));
            if (!verifier.verify(Base64.decode(proof, Base64.NO_WRAP))) return false;
            Signature.getInstance(ALGORITHM).initSign((PrivateKey) store.getKey(PROOF, null));
            return true;
        } catch (Exception unavailable) { return false; }
    }

    static String current(Context app) {
        var prefs = app.getSharedPreferences("remote_control", Context.MODE_PRIVATE);
        String proof = prefs.getString(PROOF, null);
        return verified(proof, RemoteAccess.fullGrant(app)) && proof.equals(prefs.getString(PROOF, null)) ? proof : null;
    }

    static boolean enable(Context app, String grant, String proof) {
        if (!verified(proof, grant)) return false;
        synchronized (RemoteAccess.class) {
            if (!grant.equals(RemoteAccess.fullGrant(app))) return false;
            HandsRecipe.removeAuthorized(app);
            return app.getSharedPreferences("remote_control", Context.MODE_PRIVATE)
                    .edit().putString(PROOF, proof).commit();
        }
    }

    static void revoke(Context app) {
        synchronized (RemoteAccess.class) {
            app.getSharedPreferences("remote_control", Context.MODE_PRIVATE).edit().remove(PROOF).commit();
            HandsRecipe.removeAuthorized(app);
        }
    }
}
