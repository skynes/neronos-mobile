package net.skynes.neronos.system;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.app.NotificationManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.PowerGestures;

/** Non-exported. The only write in v1 is behind a local positive button, never an IPC method. */
public final class WifiApprovalActivity extends Activity {
    private boolean allowed() {
        long issued = getIntent().getLongExtra("issued", -1);
        int operation = getIntent().getIntExtra("operation", 1);
        boolean permission = operation == BridgeV2.OP_ROOT_DIAGNOSTIC ? RootDiagnostics.supported(this)
                : operation == BridgeV2.OP_POWER_GESTURE ? NeronSystemService.canRename(this)
                && PowerGestures.valid(getIntent().getStringExtra("deviceName"))
                : operation == BridgeV2.OP_AMBIENT ? NeronSystemService.canRename(this)
                && AmbientSettings.valid(getIntent().getStringExtra("deviceName"))
                : operation == BridgeV2.OP_RENAME ? NeronSystemService.canRename(this)
                && BridgePolicy.validDeviceName(getIntent().getStringExtra("deviceName"))
                : operation == net.skynes.neronos.bridge.BridgeV2.OP_BLUETOOTH
                ? NeronSystemService.canChangeBluetooth(this)
                : operation == net.skynes.neronos.bridge.BridgeV2.OP_POWER_SAVE
                ? NeronSystemService.canChangePowerSave(this)
                : operation == net.skynes.neronos.bridge.BridgeV2.OP_DND
                ? NeronSystemService.canChangeDnd(this)
                : operation == net.skynes.neronos.bridge.BridgeV2.OP_BRIGHTNESS
                || operation == net.skynes.neronos.bridge.BridgeV2.OP_ROTATION
                || operation == net.skynes.neronos.bridge.BridgeV2.OP_TIMEOUT
                ? NeronSystemService.canChangeSettings(this)
                : NeronSystemService.canChangeWifi(this);
        return BridgePolicy.freshConfirmation(issued, SystemClock.elapsedRealtime())
                && getIntent().hasExtra("enable") && permission;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!allowed()) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        boolean enable = getIntent().getBooleanExtra("enable", false);
        int operation = getIntent().getIntExtra("operation", 1);
        boolean bluetooth = operation == net.skynes.neronos.bridge.BridgeV2.OP_BLUETOOTH;
        boolean dnd = operation == net.skynes.neronos.bridge.BridgeV2.OP_DND;
        boolean powerSave = operation == net.skynes.neronos.bridge.BridgeV2.OP_POWER_SAVE;
        int value = getIntent().getIntExtra("value", 0);
        String displayNotice = switch (operation) {
            case BridgeV2.OP_ROOT_DIAGNOSTIC -> switch (getIntent().getStringExtra("deviceName")) {
                case "root_reboot" -> getString(R.string.root_reboot);
                case "root_saver_on" -> getString(R.string.power_save_enable_notice);
                case "root_saver_off" -> getString(R.string.power_save_disable_notice);
                default -> getString(R.string.root_notice, getIntent().getStringExtra("deviceName"));
            };
            case BridgeV2.OP_POWER_GESTURE -> {
                String change = getIntent().getStringExtra("deviceName");
                String action = getResources().getStringArray(R.array.neron_power_actions)[
                        PowerGestures.ACTIONS.indexOf(change.substring(7))];
                yield getString(change.startsWith("double=") ? R.string.neron_power_confirm_double
                        : R.string.neron_power_confirm_triple, action);
            }
            case BridgeV2.OP_AMBIENT -> AmbientSettings.notice(this, getIntent().getStringExtra("deviceName"));
            case BridgeV2.OP_RENAME -> getString(R.string.rename_notice, getIntent().getStringExtra("deviceName"));
            case BridgeV2.OP_BRIGHTNESS -> getString(R.string.brightness_notice, value);
            case BridgeV2.OP_TIMEOUT -> getString(R.string.timeout_notice,
                    java.text.NumberFormat.getNumberInstance().format(value / 1000.0));
            case BridgeV2.OP_ROTATION -> getString(enable ? R.string.rotation_on_notice : R.string.rotation_off_notice);
            default -> null;
        };
        setTitle(operation == BridgeV2.OP_ROOT_DIAGNOSTIC ? R.string.root_title
                : operation == BridgeV2.OP_POWER_GESTURE ? R.string.neron_power_title
                : operation == BridgeV2.OP_RENAME ? R.string.rename_title : displayNotice != null ? R.string.display_title
                : powerSave ? enable ? R.string.power_save_enable_title : R.string.power_save_disable_title
                : dnd ? enable ? R.string.dnd_enable_title : R.string.dnd_disable_title
                : bluetooth ? enable ? R.string.bluetooth_enable_title : R.string.bluetooth_disable_title
                : enable ? R.string.enable_title : R.string.disable_title);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);
        TextView message = new TextView(this);
        if (displayNotice != null) message.setText(displayNotice);
        else message.setText(powerSave ? enable ? R.string.power_save_enable_notice : R.string.power_save_disable_notice
                : dnd ? enable ? R.string.dnd_enable_notice : R.string.dnd_disable_notice
                : bluetooth ? enable ? R.string.bluetooth_enable_notice : R.string.bluetooth_disable_notice
                : enable ? R.string.enable_notice : R.string.disable_notice);
        message.setPadding(0, 0, 0, pad);
        body.addView(message);
        if (operation == BridgeV2.OP_AMBIENT) {
            AmbientSettings.preview(this, body, getIntent().getStringExtra("deviceName"));
        }
        Button cancel = new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(v -> {
            NeronSystemService.declineOperation(getIntent().getStringExtra("requestId"));
            finish();
        });
        body.addView(cancel);
        Button confirm = new Button(this, null, 0, R.style.NeronAlertPrimary);
        confirm.setText(displayNotice != null ? R.string.display_apply
                : powerSave ? enable ? R.string.power_save_enable : R.string.power_save_disable
                : dnd ? enable ? R.string.dnd_enable : R.string.dnd_disable
                : bluetooth ? enable ? R.string.bluetooth_enable : R.string.bluetooth_disable
                : enable ? R.string.enable : R.string.disable);
        confirm.setFilterTouchesWhenObscured(true);
        confirm.setOnClickListener(v -> {
            v.setEnabled(false);
            if (operation == BridgeV2.OP_ROOT_DIAGNOSTIC) {
                cancel.setEnabled(false);
                if (!hasWindowFocus() || !allowed()) { finish(); return; }
                new Thread(() -> {
                    boolean accepted = NeronSystemService.confirmOperation(getIntent(), () -> requestChange(enable));
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        Toast.makeText(this, accepted ? R.string.requested : R.string.denied, Toast.LENGTH_SHORT).show();
                        finish();
                    });
                }, "NeronRootApproval").start();
                return;
            }
            boolean requested = allowed() && NeronSystemService.confirmOperation(getIntent(), () -> requestChange(enable));
            Toast.makeText(this, requested ? R.string.requested : R.string.denied, Toast.LENGTH_SHORT).show();
            finish();
        });
        body.addView(confirm);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        return (event.getFlags() & obscured) == 0 && super.dispatchTouchEvent(event);
    }

    @SuppressWarnings("deprecation") // Exemption for preinstalled system apps. Never called in APK-only mode.
    private boolean requestChange(boolean enable) {
        int operation = getIntent().getIntExtra("operation", 1);
        try {
            if (operation == BridgeV2.OP_ROOT_DIAGNOSTIC) {
                return RootDiagnostics.run(this, getIntent().getStringExtra("deviceName"),
                        getIntent().getIntExtra("value", 0), true);
            }
            if (operation == BridgeV2.OP_POWER_GESTURE) {
                String change = getIntent().getStringExtra("deviceName");
                return NeronSystemService.canRename(this) && PowerGestures.valid(change)
                        && PowerGestures.write(getContentResolver(), change.startsWith("double=") ? 2 : 3,
                                change.substring(7));
            }
            if (operation == BridgeV2.OP_AMBIENT) {
                return AmbientSettings.apply(this, getIntent().getStringExtra("deviceName"));
            }
            if (operation == BridgeV2.OP_RENAME) {
                String name = getIntent().getStringExtra("deviceName");
                return NeronSystemService.canRename(this) && BridgePolicy.validDeviceName(name)
                        && Settings.Global.putString(getContentResolver(), Settings.Global.DEVICE_NAME, name)
                        && name.equals(Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME));
            }
            if (operation == net.skynes.neronos.bridge.BridgeV2.OP_POWER_SAVE) {
                if (!NeronSystemService.canChangePowerSave(this)) return false;
                PowerManager power = getSystemService(PowerManager.class);
                if (power == null) return false;
                java.lang.reflect.Method setter = PowerManager.class
                        .getMethod("setPowerSaveModeEnabled", boolean.class);
                return Boolean.TRUE.equals(setter.invoke(power, enable));
            }
            if (operation == net.skynes.neronos.bridge.BridgeV2.OP_BRIGHTNESS
                    || operation == net.skynes.neronos.bridge.BridgeV2.OP_ROTATION
                    || operation == net.skynes.neronos.bridge.BridgeV2.OP_TIMEOUT) {
                int value = getIntent().getIntExtra("value", 0);
                if (operation == net.skynes.neronos.bridge.BridgeV2.OP_BRIGHTNESS) {
                    if (!Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)) return false;
                    return Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, value);
                }
                if (operation == net.skynes.neronos.bridge.BridgeV2.OP_ROTATION) {
                    return Settings.System.putInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION,
                            enable ? 1 : 0);
                }
                return Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, value);
            }
            if (operation == net.skynes.neronos.bridge.BridgeV2.OP_DND) {
                NotificationManager manager = getSystemService(NotificationManager.class);
                if (manager == null) return false;
                manager.setInterruptionFilter(enable ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL);
                return true;
            }
            if (operation == net.skynes.neronos.bridge.BridgeV2.OP_BLUETOOTH) {
                BluetoothManager manager = getSystemService(BluetoothManager.class);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                return adapter != null && (enable ? adapter.enable() : adapter.disable());
            }
            WifiManager wifi = getSystemService(WifiManager.class);
            return wifi != null && wifi.setWifiEnabled(enable);
        } catch (ReflectiveOperationException | SecurityException | IllegalStateException | LinkageError denied) {
            return false;
        }
    }
}
