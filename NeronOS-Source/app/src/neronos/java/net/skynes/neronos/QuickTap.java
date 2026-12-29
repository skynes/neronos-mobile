package net.skynes.neronos;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;

import com.f2p.neron.R;

public final class QuickTap extends BroadcastReceiver implements SensorEventListener, AutoCloseable {
    enum Action {
        OFF(R.string.tap_off), NOTIFICATIONS(R.string.tap_notifications),
        SCREENSHOT(R.string.tap_screenshot), MEDIA(R.string.tap_media);

        final int label;
        Action(int label) { this.label = label; }
    }

    private static final String KEY = "back_tap_action";
    private static QuickTap connected;
    private final AccessibilityService service;
    private final SensorManager sensors;
    private final Sensor accelerometer;
    private final SharedPreferences preferences;
    private Action action;
    private BackTapDetector detector;

    public QuickTap(AccessibilityService service) {
        this.service = service;
        sensors = service.getSystemService(SensorManager.class);
        accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        preferences = service.getSharedPreferences("phone_gestures", Context.MODE_PRIVATE);
        action = Action.valueOf(preferences.getString(KEY, Action.OFF.name()));
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        service.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
        connected = this;
        update();
    }

    static boolean available() { return connected != null && connected.accelerometer != null; }
    static Action selected() { return connected == null ? Action.OFF : connected.action; }

    static boolean select(Action next) {
        QuickTap current = connected;
        if (!available() || !current.unlocked()) return false;
        Action previous = current.action;
        current.action = next;
        current.update();
        if (next != Action.OFF && current.detector == null) {
            current.action = previous;
            current.update();
            return false;
        }
        current.preferences.edit().putString(KEY, next.name()).apply();
        return true;
    }

    private boolean unlocked() {
        return service.getSystemService(PowerManager.class).isInteractive()
                && !service.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private void stop() {
        if (detector != null) sensors.unregisterListener(this);
        detector = null;
    }

    private void update() {
        stop();
        if (action != Action.OFF && accelerometer != null && unlocked()
                && sensors.registerListener(this, accelerometer, 10_000)) detector = new BackTapDetector();
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) stop();
        else update();
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (detector == null || !detector.sample(event.timestamp / 1_000_000,
                event.values[0], event.values[1], event.values[2])) return;
        if (!unlocked() || SystemClock.elapsedRealtimeNanos() - event.timestamp > 150_000_000L) return;
        switch (action) {
            case NOTIFICATIONS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
            case SCREENSHOT -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
            case MEDIA -> {
                var audio = service.getSystemService(AudioManager.class);
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            }
            case OFF -> { }
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    @Override public void close() {
        if (connected == this) connected = null;
        service.unregisterReceiver(this);
        stop();
    }
}
