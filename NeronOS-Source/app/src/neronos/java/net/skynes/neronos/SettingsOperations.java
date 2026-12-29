package net.skynes.neronos;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;

import com.f2p.neron.R;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static net.skynes.neronos.TaskJournal.Outcome;

/** Only fixed Android panels or a one-shot system dialog. A launch is never a successful change. */
final class SettingsOperations {
    private static final int SHORT_TIMEOUT_MS = 60_000;
    private static final int MIN_BRIGHTNESS = 1;
    private static final int MAX_BRIGHTNESS = 255;
    private static final int BRIGHTNESS_STEP = 32;

    private SettingsOperations() {}

    record Result(Outcome outcome, int message, Integer expectedValue) {
        Result(Outcome outcome, int message) { this(outcome, message, null); }
    }

    static boolean foreground(Activity activity) {
        KeyguardManager lock = activity.getSystemService(KeyguardManager.class);
        return activity.hasWindowFocus() && !activity.isFinishing() && !activity.isDestroyed()
                && lock != null && !lock.isKeyguardLocked();
    }

    static Result observe(Context context, LocalCommand command) {
        return observe(context, command, null);
    }

    static Result observe(Context context, LocalCommand command, Integer expectedValue) {
        if (command == LocalCommand.BRIGHTNESS_UP || command == LocalCommand.BRIGHTNESS_DOWN) {
            if (expectedValue == null || expectedValue < MIN_BRIGHTNESS || expectedValue > MAX_BRIGHTNESS) return null;
            int brightness;
            try {
                brightness = Settings.System.getInt(context.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, -1);
            } catch (SecurityException unavailable) {
                return null;
            }
            if (brightness < MIN_BRIGHTNESS || brightness > MAX_BRIGHTNESS) return null;
            boolean matched = isExpectedBrightness(brightness, expectedValue);
            return new Result(matched ? Outcome.DONE : Outcome.CHOOSER,
                    matched ? R.string.control_brightness_confirmed
                            : R.string.control_verifying, expectedValue);
        }
        if (command == LocalCommand.TIMEOUT_SHORT) {
            int timeout;
            try {
                timeout = Settings.System.getInt(context.getContentResolver(),
                        Settings.System.SCREEN_OFF_TIMEOUT, 0);
            } catch (SecurityException unavailable) {
                return null;
            }
            return new Result(isShortTimeout(timeout) ? Outcome.DONE : Outcome.CHOOSER,
                    R.string.control_timeout_short_confirmed);
        }
        boolean enabled;
        boolean requested = switch (command) {
            case WIFI_ON, BLUETOOTH_ON, DND_ON, ROTATION_ON, POWER_SAVE_ON -> true;
            case WIFI_OFF, BLUETOOTH_OFF, DND_OFF, ROTATION_OFF, POWER_SAVE_OFF -> false;
            default -> throw new IllegalArgumentException("Unsupported setting");
        };
        try {
            switch (command) {
                case WIFI_ON, WIFI_OFF -> {
                    var wifi = context.getApplicationContext().getSystemService(WifiManager.class);
                    if (wifi == null) return null;
                    int state = wifi.getWifiState();
                    if (state != WifiManager.WIFI_STATE_ENABLED && state != WifiManager.WIFI_STATE_DISABLED) return null;
                    enabled = state == WifiManager.WIFI_STATE_ENABLED;
                }
                case BLUETOOTH_ON, BLUETOOTH_OFF -> {
                    var manager = context.getSystemService(BluetoothManager.class);
                    BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                    if (adapter == null) return null;
                    int state = adapter.getState();
                    if (state != BluetoothAdapter.STATE_ON && state != BluetoothAdapter.STATE_OFF) return null;
                    enabled = state == BluetoothAdapter.STATE_ON;
                }
            case DND_ON, DND_OFF -> {
                    var notifications = context.getSystemService(NotificationManager.class);
                    if (notifications == null) return null;
                    int filter = notifications.getCurrentInterruptionFilter();
                    if (filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) return null;
                    enabled = filter != NotificationManager.INTERRUPTION_FILTER_ALL;
                }
                case POWER_SAVE_ON, POWER_SAVE_OFF -> {
                    Integer flags = SystemLink.INSTANCE.snapshot();
                    if (flags == null) return null;
                    enabled = (flags & BridgePolicy.POWER_SAVE_ON) != 0;
                }
                case ROTATION_ON, ROTATION_OFF -> {
                    try {
                        int rotation = Settings.System.getInt(context.getContentResolver(),
                                Settings.System.ACCELEROMETER_ROTATION, -1);
                        if (rotation != 0 && rotation != 1) return null;
                        enabled = rotation == 1;
                    }
                    catch (SecurityException unavailable) { return null; }
                }
                case BRIGHTNESS_UP, BRIGHTNESS_DOWN, TIMEOUT_SHORT -> { return null; }
                default -> throw new IllegalArgumentException("Unsupported setting");
            }
        } catch (SecurityException | IllegalStateException unavailable) {
            return null;
        }
        int message = switch (command) {
            case WIFI_ON, WIFI_OFF -> enabled ? R.string.home_wifi_on : R.string.home_wifi_off;
            case BLUETOOTH_ON, BLUETOOTH_OFF -> enabled ? R.string.control_bt_enabled : R.string.control_bt_disabled;
            case POWER_SAVE_ON, POWER_SAVE_OFF -> enabled
                    ? R.string.control_power_save_enabled : R.string.control_power_save_disabled;
            case ROTATION_ON, ROTATION_OFF -> enabled ? R.string.control_rotation_on : R.string.control_rotation_off;
            default -> enabled ? R.string.control_dnd_enabled : R.string.control_dnd_disabled;
        };
        return new Result(enabled == requested ? Outcome.DONE : Outcome.CHOOSER, message);
    }

    static boolean isShortTimeout(int timeoutMs) {
        return timeoutMs > 0 && timeoutMs <= SHORT_TIMEOUT_MS;
    }

    static int brightnessTarget(LocalCommand command, int brightness) {
        if (command != LocalCommand.BRIGHTNESS_UP && command != LocalCommand.BRIGHTNESS_DOWN) {
            throw new IllegalArgumentException("Unsupported brightness command");
        }
        if (brightness < MIN_BRIGHTNESS || brightness > MAX_BRIGHTNESS) {
            throw new IllegalArgumentException("Invalid brightness");
        }
        return Math.max(MIN_BRIGHTNESS, Math.min(MAX_BRIGHTNESS,
                brightness + (command == LocalCommand.BRIGHTNESS_UP ? BRIGHTNESS_STEP : -BRIGHTNESS_STEP)));
    }

    static boolean isExpectedBrightness(int actual, int expected) {
        return actual >= MIN_BRIGHTNESS && actual <= MAX_BRIGHTNESS
                && expected >= MIN_BRIGHTNESS && expected <= MAX_BRIGHTNESS && actual == expected;
    }

    static void open(Activity owner, LocalCommand command, BooleanSupplier active, Consumer<Result> report) {
        open(owner, command, active, report, false);
    }

    static void open(Activity owner, LocalCommand command, BooleanSupplier active, Consumer<Result> report,
                     boolean exactTimeout) {
        if (!active.getAsBoolean()) return;
        if (!foreground(owner)) {
            report.accept(new Result(Outcome.DENIED, R.string.control_locked));
            return;
        }
        Result current = observe(owner, command);
        if (current != null && current.outcome() == Outcome.DONE
                && !(exactTimeout && command == LocalCommand.TIMEOUT_SHORT)) {
            report.accept(current);
            return;
        }
        switch (command) {
            case WIFI_ON, WIFI_OFF -> {
                SystemLink link = SystemLink.INSTANCE;
                Integer flags = link.snapshot();
                if (flags == null || !BridgePolicy.canRequestWifi(flags)) {
                    report.accept(panel(owner, Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS));
                    return;
                }
                link.askWifi(command == LocalCommand.WIFI_ON, prompt -> {
                    if (!active.getAsBoolean()) return;
                    if (prompt == null || !foreground(owner)) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                        return;
                    }
                    ActivityOptions options = ActivityOptions.makeBasic();
                    options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                            ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                            : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    try {
                        prompt.send(owner, 0, null, null, null, null, options.toBundle());
                        report.accept(new Result(Outcome.CHOOSER, R.string.control_wifi_dialog));
                    } catch (PendingIntent.CanceledException | SecurityException denied) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                    }
                });
            }
            case BLUETOOTH_ON, BLUETOOTH_OFF -> {
                SystemLink link = SystemLink.INSTANCE;
                Integer flags = link.snapshot();
                if (flags == null || !BridgePolicy.canRequestBluetooth(flags)) {
                    report.accept(panel(owner, Settings.ACTION_BLUETOOTH_SETTINGS, null));
                    return;
                }
                link.askBluetooth(command == LocalCommand.BLUETOOTH_ON, prompt -> {
                    if (!active.getAsBoolean()) return;
                    if (prompt == null || !foreground(owner)) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                        return;
                    }
                    ActivityOptions options = ActivityOptions.makeBasic();
                    options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                            ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                            : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    try {
                        prompt.send(owner, 0, null, null, null, null, options.toBundle());
                        report.accept(new Result(Outcome.CHOOSER, R.string.control_bluetooth_dialog));
                    } catch (PendingIntent.CanceledException | SecurityException denied) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                    }
                });
            }
            case POWER_SAVE_ON, POWER_SAVE_OFF -> {
                SystemLink link = SystemLink.INSTANCE;
                Integer flags = link.snapshot();
                if (flags == null || !BridgePolicy.canRequestPowerSave(flags)) {
                    report.accept(panel(owner, Settings.ACTION_BATTERY_SAVER_SETTINGS, null));
                    return;
                }
                link.askDisplay(BridgeV2.OP_POWER_SAVE, command == LocalCommand.POWER_SAVE_ON, 0,
                        prompt -> sendPrompt(owner, prompt, active, report, R.string.control_power_save_dialog));
            }
            case BRIGHTNESS_UP, BRIGHTNESS_DOWN, ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT -> {
                int operation = switch (command) {
                    case BRIGHTNESS_UP, BRIGHTNESS_DOWN -> BridgeV2.OP_BRIGHTNESS;
                    case ROTATION_ON, ROTATION_OFF -> BridgeV2.OP_ROTATION;
                    default -> BridgeV2.OP_TIMEOUT;
                };
                boolean enable = command != LocalCommand.ROTATION_OFF;
                int value = 0;
                try {
                    if (command == LocalCommand.BRIGHTNESS_UP || command == LocalCommand.BRIGHTNESS_DOWN) {
                        int brightnessCurrent = Settings.System.getInt(owner.getContentResolver(),
                                Settings.System.SCREEN_BRIGHTNESS, -1);
                        if (brightnessCurrent < MIN_BRIGHTNESS || brightnessCurrent > MAX_BRIGHTNESS) {
                            report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                            return;
                        }
                        value = brightnessTarget(command, brightnessCurrent);
                        if (value == brightnessCurrent) {
                            report.accept(new Result(Outcome.DONE, R.string.control_brightness_unchanged));
                            return;
                        }
                    } else if (command == LocalCommand.TIMEOUT_SHORT) {
                        value = 60_000;
                    }
                } catch (SecurityException unavailable) {
                    report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                    return;
                }
                Integer expectedValue = command == LocalCommand.BRIGHTNESS_UP || command == LocalCommand.BRIGHTNESS_DOWN
                        ? value : null;
                SystemLink.INSTANCE.askDisplay(operation, enable, value, prompt ->
                        sendPrompt(owner, prompt, active, result -> report.accept(
                                result.outcome() == Outcome.CHOOSER && expectedValue != null
                                        ? new Result(result.outcome(), result.message(), expectedValue)
                                        : result)));
            }
            case DND_ON, DND_OFF -> {
                SystemLink link = SystemLink.INSTANCE;
                Integer flags = link.snapshot();
                if (flags == null || !BridgePolicy.canRequestDnd(flags)) {
                    report.accept(panel(owner, "android.settings.ZEN_MODE_SETTINGS", Settings.ACTION_SOUND_SETTINGS));
                    return;
                }
                link.askDnd(command == LocalCommand.DND_ON, prompt -> {
                    if (!active.getAsBoolean()) return;
                    if (prompt == null || !foreground(owner)) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                        return;
                    }
                    ActivityOptions options = ActivityOptions.makeBasic();
                    options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                            ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                            : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    try {
                        prompt.send(owner, 0, null, null, null, null, options.toBundle());
                        report.accept(new Result(Outcome.CHOOSER, R.string.control_panel));
                    } catch (PendingIntent.CanceledException | SecurityException denied) {
                        report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
                    }
                });
            }
            default -> throw new IllegalArgumentException("Unsupported setting");
        }
    }

    private static void sendPrompt(Activity owner, PendingIntent prompt, BooleanSupplier active,
                                   Consumer<Result> report) {
        sendPrompt(owner, prompt, active, report, R.string.control_panel);
    }

    private static void sendPrompt(Activity owner, PendingIntent prompt, BooleanSupplier active,
                                   Consumer<Result> report, int message) {
        if (!active.getAsBoolean() || prompt == null || !foreground(owner)) {
            report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
            return;
        }
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        try {
            prompt.send(owner, 0, null, null, null, null, options.toBundle());
            report.accept(new Result(Outcome.CHOOSER, message));
        } catch (PendingIntent.CanceledException | SecurityException denied) {
            report.accept(new Result(Outcome.DENIED, R.string.control_unconfirmed));
        }
    }

    private static Result panel(Activity owner, String action, String fallback) {
        try {
            owner.startActivity(new Intent(action));
            return new Result(Outcome.CHOOSER, R.string.control_panel);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return fallback != null ? panel(owner, fallback, null) : new Result(Outcome.ERROR, R.string.home_unavailable);
        }
    }

    static LocalTools.Reply volume(Activity owner, boolean up) {
        AudioManager audio = owner.getSystemService(AudioManager.class);
        try {
            if (!foreground(owner) || audio == null || audio.isVolumeFixed()
                    || audio.getMode() != AudioManager.MODE_NORMAL) {
                return new LocalTools.Reply(Outcome.DENIED, owner.getString(R.string.control_audio_denied));
            }
            int stream = AudioManager.STREAM_MUSIC;
            int before = audio.getStreamVolume(stream);
            int max = audio.getStreamMaxVolume(stream);
            int target = Math.max(audio.getStreamMinVolume(stream), Math.min(max, before + (up ? 1 : -1)));
            if (target != before) audio.setStreamVolume(stream, target, 0);
            int after = audio.getStreamVolume(stream);
            if (up ? after > before : after < before) {
                return new LocalTools.Reply(Outcome.DONE, owner.getString(R.string.control_volume, after, max));
            }
            return new LocalTools.Reply(Outcome.REQUESTED, owner.getString(R.string.control_unchanged, after, max));
        } catch (SecurityException | IllegalStateException denied) {
            return new LocalTools.Reply(Outcome.DENIED, owner.getString(R.string.control_audio_denied));
        }
    }
}
