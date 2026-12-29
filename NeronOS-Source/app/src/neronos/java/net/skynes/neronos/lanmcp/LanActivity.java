package net.skynes.neronos.lanmcp;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import com.f2p.neron.classes.device.AccessActivity;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.RemoteAccess;

public final class LanActivity extends AccessActivity {
    private TextView status, code;
    private Button toggle, pair;
    private ImageView image;
    private View panel;
    private android.widget.RadioGroup transport;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        bindAccess(R.layout.neron_lan, R.id.lan_screen);
        status = findViewById(R.id.lan_status);
        code = findViewById(R.id.lan_code);
        image = findViewById(R.id.lan_qr);
        panel = findViewById(R.id.lan_panel);
        toggle = findViewById(R.id.lan_toggle);
        Button computers = findViewById(R.id.lan_pcs);
        computers.setOnClickListener(view -> showComputers());
        TrustedPc.changed.observe(this, changed -> computers.setText(TrustedPc.current(this) == null ? R.string.lan_pcs : R.string.lan_pending));
        transport = findViewById(R.id.lan_transport);
        android.widget.CheckBox routed = findViewById(R.id.lan_routed);
        var preferences = getPreferences(MODE_PRIVATE);
        routed.setChecked(preferences.getBoolean("routed", true));
        routed.setOnClickListener(view -> preferences.edit().putBoolean("routed", routed.isChecked()).apply());
        transport.setOnCheckedChangeListener((group, id) -> routed.setVisibility(id == R.id.lan_wifi ? View.VISIBLE : View.GONE));
        image.setOnClickListener(view -> exportCode(false));
        findViewById(R.id.lan_copy).setOnClickListener(view -> exportCode(false));
        findViewById(R.id.lan_share).setOnClickListener(view -> exportCode(true));
        findViewById(R.id.remote_write_settings).setOnClickListener(view -> {
            if (!canEditAccess() || RemoteAccess.level(this) == RemoteAccess.Level.ASK) return;
            Intent intent = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:" + getPackageName()));
            if (intent.resolveActivity(getPackageManager()) != null) startActivity(intent);
        });
        findViewById(R.id.esim_input).setOnClickListener(view -> {
            if (canEditAccess()) com.f2p.neron.classes.device.EsimInput.show(this);
        });
        pair = findViewById(R.id.lan_pair);
        findViewById(R.id.lan_back).setOnClickListener(view -> finish());
        toggle.setOnClickListener(view -> {
            if (!hasWindowFocus()) return;
            if (LanService.state.getValue() != null) {
                startService(new Intent(this, LanService.class).setAction(LanService.STOP));
            } else if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 42);
            } else if (!LanService.visible(this)) {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            } else enable();
        });
        pair.setOnClickListener(view -> {
            if (!hasWindowFocus()) return;
            if (panel.getVisibility() == View.VISIBLE) hideCode(); else showCode();
        });
        findViewById(R.id.lan_manual).setOnClickListener(view -> {
            if (!hasWindowFocus() || panel.getVisibility() != View.VISIBLE) return;
            code.setText(LanService.state.getValue());
            code.setVisibility(View.VISIBLE);
        });
        findViewById(R.id.lan_revoke).setOnClickListener(view -> {
            if (hasWindowFocus()) startService(new Intent(this, LanService.class).setAction(LanService.ROTATE));
        });
        LanService.state.observe(this, value -> {
            hideCode();
            if (value != null) transport.check(LanService.mode);
            routed.setEnabled(value == null);
            if (value != null) routed.setChecked(LanService.routed);
            for (int index = 0; index < transport.getChildCount(); index++) transport.getChildAt(index).setEnabled(value == null);
            status.setText(value == null ? R.string.lan_off : LanService.message(!value.isEmpty()));
            toggle.setText(value == null ? R.string.lan_enable : R.string.lan_disable);
            int visibility = value != null && !value.isEmpty() ? View.VISIBLE : View.GONE;
            pair.setVisibility(visibility);
            findViewById(R.id.lan_revoke).setVisibility(visibility);
        });
    }

    @Override protected void refreshRemote() {
        super.refreshRemote();
        boolean allowed = RemoteAccess.enabled(this);
        var selected = RemoteAccess.level(this);
        findViewById(R.id.remote_write_settings).setVisibility(selected != RemoteAccess.Level.ASK && !Settings.System.canWrite(this) ? View.VISIBLE : View.GONE);
        toggle.setEnabled(allowed);
        if (!allowed) hideCode();
    }

    private void showComputers() {
        if (!canEditAccess()) return;
        var request = TrustedPc.current(this);
        if (request != null) {
            startActivity(new Intent(this, PcConsent.class).putExtra("fingerprint", request.key()));
            return;
        }
        var builder = new android.app.AlertDialog.Builder(this).setTitle(R.string.lan_pcs);
        var keys = TrustedPc.list(this);
        if (keys.isEmpty()) builder.setMessage(R.string.lan_empty);
        else builder.setItems(keys.stream().map(key -> getString(R.string.lan_revoke_pc, key.substring(0, 16),
                TrustedPc.remaining(this, key) / 60000)).toArray(String[]::new), (dialog, which) -> TrustedPc.revoke(this, keys.get(which)));
        builder.setNegativeButton(android.R.string.cancel, null);
        var dialog = builder.create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setHideOverlayWindows(true);
        dialog.show();
    }

    private void enable() {
        if (!RemoteAccess.enabled(this)) return;
        int mode = transport.getCheckedRadioButtonId();
        if (mode == R.id.lan_accessory) {
            var manager = getSystemService(android.hardware.usb.UsbManager.class);
            var accessory = UsbBridge.find(manager);
            if (accessory == null || !manager.hasPermission(accessory)) {
                status.setText(R.string.lan_usb_wait);
                if (accessory != null) manager.requestPermission(accessory, android.app.PendingIntent.getBroadcast(this, 0,
                        new Intent(getPackageName() + ".USB_PERMISSION").setPackage(getPackageName()), android.app.PendingIntent.FLAG_IMMUTABLE));
                return;
            }
        }
        android.widget.CheckBox routed = findViewById(R.id.lan_routed);
        startForegroundService(new Intent(this, LanService.class).setAction(LanService.START).putExtra("mode", mode)
                .putExtra("routed", mode == R.id.lan_wifi && routed.isChecked()));
    }

    private void exportCode(boolean share) {
        String value = LanService.state.getValue();
        if (!canEditAccess() || panel.getVisibility() != View.VISIBLE || value == null || value.isEmpty()) return;
        String payload = LanCode.payload(value);
        if (share) {
            var send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, payload);
            startActivity(Intent.createChooser(send, getString(R.string.lan_share)));
        } else {
            var clip = ClipData.newPlainText(getString(R.string.lan_title), payload);
            var extras = new android.os.PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
            getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != 42) return;
        if (results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED && LanService.visible(this)) enable();
        else status.setText(R.string.lan_notice);
    }

    private void showCode() {
        String value = LanService.state.getValue();
        if (value == null || value.isEmpty()) return;
        try {
            image.setImageBitmap(Bitmap.createBitmap(LanCode.pixels(value), LanCode.SIZE, LanCode.SIZE, Bitmap.Config.ARGB_8888));
        } catch (com.google.zxing.WriterException unavailable) {
            image.setImageDrawable(null);
        }
        panel.setVisibility(View.VISIBLE);
        pair.setText(R.string.lan_hide);
    }

    private void hideCode() {
        panel.setVisibility(View.GONE);
        image.setImageDrawable(null);
        code.setText("");
        code.setVisibility(View.GONE);
        pair.setText(R.string.lan_show);
    }

    @Override protected void onPause() {
        hideCode();
        super.onPause();
    }
}
