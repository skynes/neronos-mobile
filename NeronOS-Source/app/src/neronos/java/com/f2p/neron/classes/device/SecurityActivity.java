package com.f2p.neron.classes.device;

import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.widget.TextView;
import androidx.appcompat.widget.SwitchCompat;
import com.f2p.neron.R;
import java.security.Signature;
import static android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG;

public final class SecurityActivity extends AccessActivity {
    private CancellationSignal prompt;
    private String grant, proof;
    private boolean resumed;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        bindAccess(R.layout.neron_security, R.id.security_screen);
        findViewById(R.id.security_back).setOnClickListener(view -> finish());
        SwitchCompat auth = findViewById(R.id.neron_auth);
        auth.setOnClickListener(view -> {
            if (canEditAccess() && resumed && prompt == null) {
                if (!auth.isChecked()) NeronAuth.revoke(this);
                else if (available() && (grant = RemoteAccess.fullGrant(this)) != null) begin();
            }
            refreshRemote();
        });
    }

    private boolean available() {
        return getSystemService(BiometricManager.class).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    @Override protected void refreshRemote() {
        super.refreshRemote();
        boolean full = RemoteAccess.fullGrant(this) != null;
        boolean enabled = full && NeronAuth.current(this) != null;
        boolean ready = full && available();
        SwitchCompat auth = findViewById(R.id.neron_auth);
        auth.setChecked(enabled);
        auth.setEnabled(prompt == null && (enabled || ready));
        TextView status = findViewById(R.id.auth_status);
        status.setText(!full ? R.string.auth_full_required : enabled ? R.string.auth_enabled
                : !ready ? R.string.auth_unavailable : R.string.auth_disabled);
    }

    private void begin() {
        var attempt = new CancellationSignal();
        prompt = attempt;
        OsPlatform.WORKER.execute(() -> {
            try {
                var signer = NeronAuth.begin();
                runOnUiThread(() -> authenticate(attempt, signer));
            } catch (Exception unavailable) { runOnUiThread(() -> failed(attempt)); }
        });
    }

    private void authenticate(CancellationSignal attempt, Signature signer) {
        if (attempt != prompt || !canEditAccess() || !grant.equals(RemoteAccess.fullGrant(this))) {
            cancel(attempt);
            return;
        }
        try {
            new BiometricPrompt.Builder(this).setTitle(getString(R.string.neron_auth))
                    .setDescription(getString(R.string.auth_biometric)).setAllowedAuthenticators(BIOMETRIC_STRONG)
                    .setNegativeButton(getString(android.R.string.cancel), getMainExecutor(), (dialog, which) -> cancel(attempt))
                    .build().authenticate(new BiometricPrompt.CryptoObject(signer), attempt, getMainExecutor(),
                            new BiometricPrompt.AuthenticationCallback() {
                                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                    if (prompt != attempt) return;
                                    try {
                                        if (result.getCryptoObject() == null || result.getCryptoObject().getSignature() != signer) {
                                            cancel(attempt);
                                            return;
                                        }
                                        proof = NeronAuth.sign(signer, grant);
                                        complete();
                                    } catch (Exception unavailable) { failed(attempt); }
                                }
                                @Override public void onAuthenticationError(int code, CharSequence message) {
                                    if (prompt == attempt && resumed) android.widget.Toast.makeText(SecurityActivity.this, message,
                                            android.widget.Toast.LENGTH_SHORT).show();
                                    cancel(attempt);
                                }
                            });
        } catch (RuntimeException unavailable) { failed(attempt); }
    }

    private void failed(CancellationSignal attempt) {
        if (prompt != attempt) return;
        cancel(attempt);
        TextView status = findViewById(R.id.auth_status);
        status.setText(R.string.auth_unavailable);
    }

    private void complete() {
        if (proof == null || !resumed || !canEditAccess()) return;
        if (NeronAuth.enable(this, grant, proof)) cancel(prompt);
        else failed(prompt);
    }

    private void cancel(CancellationSignal attempt) {
        if (attempt == null || prompt != attempt) return;
        prompt = null;
        proof = grant = null;
        attempt.cancel();
        if (resumed) refreshRemote();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) complete();
    }

    @Override protected void onResume() { super.onResume(); resumed = true; }

    @Override protected void onPause() {
        resumed = false;
        cancel(prompt);
        super.onPause();
    }
}
