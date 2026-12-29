package net.skynes.neronos.system;

import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.UserManager;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.IOsEnrollment;
import net.skynes.neronos.bridge.OsProof;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.RSAKeyGenParameterSpec;

/** No network permission. Only the matching, preinstalled native client can relay these bodies. */
public final class OsEnrollmentService extends Service {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "neronos.registration.rsa.v1";
    private static final String READ_ID = "android.permission.READ_PRIVILEGED_PHONE_STATE";

    private final IOsEnrollment.Stub api = new IOsEnrollment.Stub() {
        @Override public int getProtocol() {
            NeronSystemService.enforceClient(OsEnrollmentService.this);
            return IOsEnrollment.PROTOCOL;
        }

        @Override public byte[] registration(String challenge) {
            return authorized(true, proof -> proof.registration(challenge, registrationSerial(),
                    getPackageManager().getPackageInfo(BridgePolicy.CLIENT, 0).versionName));
        }

        @Override public byte[] status(String challenge, String device) {
            return authorized(false, proof -> proof.status(challenge, device));
        }

        @Override public byte[] profile(String challenge, String device, String binding) {
            return authorized(false, proof -> {
                String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
                return BridgePolicy.validDeviceName(name) ? proof.profile(challenge, device, binding, name)
                        : proof.status(challenge, device);
            });
        }

        @Override public byte[] start(String challenge, String device, String current) {
            return authorized(false, proof -> proof.start(challenge, device, current));
        }

        @Override public byte[] bind(String challenge, String device, String current, String code) {
            return authorized(false, proof -> proof.bind(challenge, device, current, code));
        }

        @Override public byte[] worker(String challenge, String device, String current) {
            return authorized(false, proof -> proof.worker(challenge, device, current));
        }

        @Override public byte[] logout(String device, String current) {
            return authorized(false, proof -> proof.logout(device, current));
        }
    };

    @Override public IBinder onBind(Intent intent) { return api; }

    @SuppressLint({"HardwareIds", "MissingPermission"}) // Explicit privileged check in allowed(), ROM only.
    private String registrationSerial() { return Build.getSerial(); }

    private boolean allowed() {
        UserManager users = getSystemService(UserManager.class);
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        return users != null && lock != null && BridgePolicy.canEnroll(
                NeronSystemService.isRomPair(this), users.isSystemUser(),
                users.isUserUnlocked() && !lock.isKeyguardLocked(),
                Settings.Global.getInt(getContentResolver(), Settings.Global.DEVICE_PROVISIONED, 0) == 1
                        && Settings.Secure.getInt(getContentResolver(), "user_setup_complete", 0) == 1,
                checkSelfPermission(READ_ID) == PackageManager.PERMISSION_GRANTED);
    }

    private interface Operation { byte[] sign(OsProof proof) throws Exception; }

    private synchronized byte[] authorized(boolean create, Operation operation) {
        NeronSystemService.enforceClient(this);
        long identity = Binder.clearCallingIdentity();
        try {
            if (!allowed()) return null;
            OsProof proof = new OsProof(key(create));
            return allowed() ? operation.sign(proof) : null;
        } catch (Exception unavailable) {
            // No key material, device identifier or platform exception text in app logs.
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static KeyPair key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        if (store.containsAlias(ALIAS)) {
            var entry = (KeyStore.PrivateKeyEntry) store.getEntry(ALIAS, null);
            return new KeyPair(entry.getCertificate().getPublicKey(), entry.getPrivateKey());
        }
        if (!create) throw new IllegalStateException();
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER);
        generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new RSAKeyGenParameterSpec(3072, RSAKeyGenParameterSpec.F4))
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUnlockedDeviceRequired(true)
                .build());
        return generator.generateKeyPair();
    }
}
