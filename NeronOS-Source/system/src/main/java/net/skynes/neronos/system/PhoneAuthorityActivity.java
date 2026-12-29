package net.skynes.neronos.system;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager.Authenticators;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.*;
import java.util.List;

public final class PhoneAuthorityActivity extends Activity {
    private final CancellationSignal cancellation = new CancellationSignal();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!RootDiagnostics.authoritySettingsSupported(this)) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        var prefs = getSharedPreferences(RootDiagnostics.STORE, MODE_PRIVATE);
        var body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);
        var note = new TextView(this);
        note.setText(R.string.root_policy);
        body.addView(note);
        var levels = new RadioGroup(this);
        body.addView(levels);
        for (String level : List.of("Basic", "Standard", "Extended", "Full")) {
            var button = new RadioButton(this);
            button.setText(level);
            levels.addView(button);
            button.setChecked(level.equals(prefs.getString("level", "Standard")));
        }
        var boxes = new java.util.LinkedHashMap<String, CheckBox>();
        for (String program : net.skynes.neronos.bridge.RootPolicy.PROGRAMS) {
            var box = new CheckBox(this);
            boxes.put(program, box);
            box.setText(program);
            box.setChecked(prefs.getBoolean(program, false));
            body.addView(box);
        }
        var automatic = new CheckBox(this);
        automatic.setText(R.string.apk_authority);
        automatic.setChecked(prefs.getBoolean(ExternalInstaller.GRANT, false));
        body.addView(automatic);
        var updates = new CheckBox(this);
        updates.setText(R.string.own_update_authority);
        updates.setEnabled(ExternalInstaller.packageInstallAllowed(this));
        updates.setChecked(updates.isEnabled() && prefs.getBoolean(OwnInstaller.GRANT, false));
        body.addView(updates);
        var appLifecycle = new CheckBox(this);
        appLifecycle.setText(R.string.app_lifecycle_authority);
        appLifecycle.setChecked(prefs.getBoolean(RootDiagnostics.APP_LIFECYCLE, false));
        body.addView(appLifecycle);
        var save = new Button(this, null, 0, R.style.NeronAlertPrimary);
        save.setText(android.R.string.ok);
        save.setOnClickListener(view -> {
            RadioButton selected = levels.findViewById(levels.getCheckedRadioButtonId());
            if (selected == null || !hasWindowFocus()) return;
            String level = selected.getText().toString();
            var grants = new java.util.ArrayList<String>();
            boxes.forEach((program, box) -> { if (box.isChecked()) grants.add(program); });
            boolean install = automatic.isChecked() && "Full".equals(level);
            boolean ownUpdates = updates.isChecked() && ExternalInstaller.packageInstallAllowed(this);
            boolean lifecycle = appLifecycle.isChecked() && "Full".equals(level);
            boolean needsDiagnostics = install || !grants.isEmpty();
            if (!canSaveAuthority(needsDiagnostics)) return;
            if (install) grants.add("Full Access: APK");
            if (ownUpdates) grants.add(getString(R.string.own_update_authority));
            if (lifecycle) grants.add("Full Access: apps");
            save.setEnabled(false);
            new BiometricPrompt.Builder(this).setTitle(getString(R.string.root_title))
                    .setSubtitle(level).setDescription(String.join(", ", grants))
                    .setAllowedAuthenticators(Authenticators.DEVICE_CREDENTIAL).build()
                    .authenticate(cancellation, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (!isFinishing() && !isDestroyed() && canSaveAuthority(needsDiagnostics)) {
                                var editor = prefs.edit().putString("level", level);
                                editor.putBoolean(ExternalInstaller.GRANT, install);
                                editor.putBoolean(OwnInstaller.GRANT, ownUpdates);
                                editor.putBoolean(RootDiagnostics.APP_LIFECYCLE, lifecycle);
                                for (String program : boxes.keySet()) editor.putBoolean(program, grants.contains(program));
                                Toast.makeText(PhoneAuthorityActivity.this, editor.commit() ? R.string.authority_saved
                                        : R.string.authority_failed, Toast.LENGTH_LONG).show();
                            }
                            finish();
                        }
                        @Override public void onAuthenticationError(int code, CharSequence message) { finish(); }
                    });
        });
        body.addView(save);
        var scroll = new ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
    }

    private boolean canSaveAuthority(boolean needsDiagnostics) {
        if (!RootDiagnostics.authoritySettingsSupported(this)) {
            Toast.makeText(this, R.string.authority_failed, Toast.LENGTH_LONG).show();
            return false;
        }
        if (needsDiagnostics && !RootDiagnostics.supported(this)) {
            Toast.makeText(this, R.string.authority_unavailable, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return (event.getFlags() & (MotionEvent.FLAG_WINDOW_IS_OBSCURED
                | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) == 0 && super.dispatchTouchEvent(event);
    }

    @Override protected void onDestroy() {
        cancellation.cancel();
        super.onDestroy();
    }
}
