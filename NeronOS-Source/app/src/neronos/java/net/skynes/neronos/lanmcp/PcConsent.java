package net.skynes.neronos.lanmcp;

import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.AccessActivity;

public final class PcConsent extends AccessActivity {
    private TrustedPc.Request active;
    private AlertDialog prompt;
    private final android.os.CancellationSignal authentication = new android.os.CancellationSignal();

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        var request = TrustedPc.current(this);
        if (request == null || !request.key().equals(getIntent().getStringExtra("fingerprint"))
                || getDisplay() == null || getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY || isInMultiWindowMode()) {
            finish();
            return;
        }
        active = request;
        TrustedPc.changed.observe(this, ignored -> {
            if (TrustedPc.current(this) != active) finish();
        });
        prompt = new AlertDialog.Builder(this).setTitle(R.string.lan_pcs)
                .setMessage(getString(R.string.lan_compare, request.level(), request.key()))
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> decline())
                .setNeutralButton(R.string.lan_day, null)
                .setPositiveButton(R.string.lan_week, null)
                .setOnCancelListener(dialog -> decline()).create();
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.getWindow().setHideOverlayWindows(true);
        prompt.show();
        durationButton(prompt, AlertDialog.BUTTON_NEUTRAL, request, 1);
        durationButton(prompt, AlertDialog.BUTTON_POSITIVE, request, 7);
    }

    @Override protected void refreshRemote() {}

    private void decline() {
        TrustedPc.cancel(active);
        finish();
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations() && !isFinishing()) decline();
        super.onStop();
    }

    @Override protected void onDestroy() {
        authentication.cancel();
        if (prompt != null) prompt.dismiss();
        super.onDestroy();
    }

    private void durationButton(android.app.AlertDialog dialog, int which, TrustedPc.Request request, int days) {
        var button = dialog.getButton(which);
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(view -> {
            if (!view.hasWindowFocus() || view.getDisplay() == null || view.getDisplay().getDisplayId() != android.view.Display.DEFAULT_DISPLAY) return;
            dialog.dismiss();
            authenticate(request, days);
        });
    }

    private void finishApproval(TrustedPc.Request request, int days, boolean authenticated) {
        if (isFinishing() || isDestroyed()) return;
        boolean granted = TrustedPc.approve(this, request, days, authenticated);
        finish();
        String message = granted ? getString(R.string.lan_granted, getString(days == 1 ? R.string.lan_day : R.string.lan_week))
                : getString(R.string.lan_not_granted);
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private void authenticate(TrustedPc.Request request, int days) {
        if (isFinishing() || isDestroyed()) return;
        if (request != TrustedPc.current(this) || !getSystemService(android.app.KeyguardManager.class).isDeviceSecure()) {
            finishApproval(request, days, false);
            return;
        }
        new android.hardware.biometrics.BiometricPrompt.Builder(this).setTitle(getString(R.string.lan_pcs))
                .setSubtitle(request.key().substring(0, 16) + " · " + getString(days == 1 ? R.string.lan_day : R.string.lan_week))
                .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(authentication, getMainExecutor(), new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult result) {
                        finishApproval(request, days, true);
                    }
                    @Override public void onAuthenticationError(int error, CharSequence message) {
                        if (isFinishing() || isDestroyed() || request != TrustedPc.current(PcConsent.this)) return;
                        decline();
                        android.widget.Toast.makeText(PcConsent.this, message, android.widget.Toast.LENGTH_LONG).show();
                    }
                });
    }
}
