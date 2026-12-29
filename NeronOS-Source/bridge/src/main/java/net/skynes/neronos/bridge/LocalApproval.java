package net.skynes.neronos.bridge;

import android.hardware.biometrics.BiometricManager.Authenticators;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class LocalApproval {
    private static final Executor WORKER = Executors.newSingleThreadExecutor();

    private LocalApproval() {}

    private record Proof(Signature signer, Signature verifier, byte[] challenge) {
        boolean verified(BiometricPrompt.CryptoObject crypto) {
            try {
                if (crypto == null || crypto.getSignature() != signer) return false;
                signer.update(challenge);
                verifier.update(challenge);
                return verifier.verify(signer.sign());
            } catch (GeneralSecurityException | RuntimeException unavailable) {
                return false;
            }
        }
    }

    private static Proof prepare(int allowed) throws GeneralSecurityException, IOException {
        int policy = KeyProperties.AUTH_DEVICE_CREDENTIAL;
        if (allowed == (Authenticators.BIOMETRIC_STRONG | Authenticators.DEVICE_CREDENTIAL)) {
            policy |= KeyProperties.AUTH_BIOMETRIC_STRONG;
        } else if (allowed != Authenticators.DEVICE_CREDENTIAL) {
            throw new GeneralSecurityException();
        }
        String alias = "neronos.local-approval.v1." + policy;
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        Signature signer = Signature.getInstance("SHA256withECDSA");
        PrivateKey key = (PrivateKey) store.getKey(alias, null);
        if (key != null) {
            try {
                signer.initSign(key);
            } catch (KeyPermanentlyInvalidatedException invalidated) {
                store.deleteEntry(alias);
                key = null;
            }
        }
        if (key == null) {
            var generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, policy).build());
            signer.initSign(generator.generateKeyPair().getPrivate());
        }
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(store.getCertificate(alias).getPublicKey());
        byte[] challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        return new Proof(signer, verifier, challenge);
    }

    public static void authenticate(BiometricPrompt prompt, CancellationSignal signal, Executor main,
            Runnable approved, Consumer<CharSequence> denied) {
        WORKER.execute(() -> {
            if (signal.isCanceled()) return;
            try {
                Proof proof = prepare(prompt.getAllowedAuthenticators());
                if (signal.isCanceled()) return;
                prompt.authenticate(new BiometricPrompt.CryptoObject(proof.signer()), signal, main,
                        new BiometricPrompt.AuthenticationCallback() {
                            private boolean completed;

                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                if (completed || signal.isCanceled()) return;
                                completed = true;
                                if (result != null && proof.verified(result.getCryptoObject())) approved.run();
                                else denied.accept(null);
                            }

                            @Override public void onAuthenticationError(int code, CharSequence message) {
                                if (completed || signal.isCanceled()) return;
                                completed = true;
                                denied.accept(message);
                            }
                        });
            } catch (GeneralSecurityException | IOException | RuntimeException unavailable) {
                main.execute(() -> {
                    if (!signal.isCanceled()) denied.accept(null);
                });
            }
        });
    }
}
