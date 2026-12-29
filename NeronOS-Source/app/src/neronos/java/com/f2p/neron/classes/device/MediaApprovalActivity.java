package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.KeyguardManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.f2p.neron.R;

/** Only a fresh system authentication can release the exact proposal displayed here. */
public final class MediaApprovalActivity extends Activity {
    private OsRegistration.Proposal displayed;
    private CancellationSignal prompt;
    private boolean resumed, authenticated, consumed;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        try { getWindow().setHideOverlayWindows(true); }
        catch (SecurityException unavailable) { finish(); return; }
        if (saved != null || (displayed = OsWorkerService.mediaReview(getIntent().getAction())) == null) {
            finish();
            return;
        }
        setTitle(R.string.os_media_title);
        var panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(20 * getResources().getDisplayMetrics().density);
        panel.setPadding(margin, margin, margin, margin);
        var description = new TextView(this);
        description.setText(R.string.os_media_trial);
        panel.addView(description);
        var allow = new Button(this, null, 0, R.style.NeronAlertPrimary);
        allow.setText(R.string.os_worker_allow);
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnClickListener(v -> {
            if (prompt != null || !focused() || !current()) return;
            allow.setEnabled(false);
            prompt = new CancellationSignal();
            try {
                new BiometricPrompt.Builder(this).setTitle(getString(R.string.os_media_title))
                        .setSubtitle(getString(R.string.os_media_confirm))
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                                | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                        .authenticate(prompt, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                if (prompt.isCanceled() || !current()) { finish(); return; }
                                authenticated = true;
                                submitIfFocused();
                            }
                            @Override public void onAuthenticationError(int code, CharSequence message) { finish(); }
                        });
            } catch (RuntimeException unavailable) { finish(); }
        });
        panel.addView(allow);
        var deny = new Button(this);
        deny.setText(android.R.string.cancel);
        deny.setOnClickListener(v -> finish());
        panel.addView(deny);
        setContentView(panel);
        panel.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (!current()) finish();
                else panel.postDelayed(this, 300);
            }
        }, 300);
    }

    private boolean current() {
        return displayed != null && displayed == OsWorkerService.mediaReview(displayed.id());
    }

    private boolean focused() {
        return resumed && hasWindowFocus() && !isFinishing() && !isDestroyed()
                && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private void submitIfFocused() {
        if (!authenticated || consumed || !focused()) return;
        if (current()) OsWorkerService.acceptMedia(this);
        finish();
    }

    OsRegistration.Proposal takeAuthenticated() {
        if (!authenticated || consumed || !focused() || !current()) return null;
        consumed = true;
        return displayed;
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) submitIfFocused();
    }
    @Override protected void onResume() { super.onResume(); resumed = true; submitIfFocused(); }
    @Override protected void onPause() {
        resumed = false;
        // The system credential UI itself may temporarily cover this Activity.
        if (prompt == null || authenticated) finish();
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (prompt != null) prompt.cancel();
        if (!consumed && current()) OsWorkerService.decline(this, displayed.id());
        super.onDestroy();
    }
}
