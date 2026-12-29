package com.f2p.neron.classes.device;

import android.content.ContentResolver;
import android.content.Context;
import android.media.AudioManager;
import android.provider.Settings;
import java.util.function.BooleanSupplier;

final class RemoteSettings {
    static String apply(Context context, OsRegistration.Proposal step, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean() || !step.live() || RemoteAccess.grant(context, step.capability()) == null) return "denied";
        try {
            String action = step.capability() + ":" + step.direction();
            if (action.equals("volume.step:up") || action.equals("volume.step:down")) {
                AudioManager audio = context.getSystemService(AudioManager.class);
                if (audio == null || audio.isVolumeFixed() || audio.getMode() != AudioManager.MODE_NORMAL) return "denied";
                int stream = AudioManager.STREAM_MUSIC;
                int before = audio.getStreamVolume(stream);
                int target = Math.max(audio.getStreamMinVolume(stream), Math.min(audio.getStreamMaxVolume(stream),
                        before + (step.direction().equals("up") ? 1 : -1)));
                if (!allowed.getAsBoolean()) return "denied";
                if (target != before) audio.setStreamVolume(stream, target, 0);
                return audio.getStreamVolume(stream) == target ? "done" : "failed";
            }
            if (!Settings.System.canWrite(context)) return "denied";
            ContentResolver resolver = context.getContentResolver();
            return switch (action) {
                case "rotation.set:on", "rotation.set:off" -> write(resolver, Settings.System.ACCELEROMETER_ROTATION,
                        step.direction().equals("on") ? 1 : 0, allowed);
                case "screen_timeout.set:60000" -> write(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 60000, allowed);
                case "brightness.step:up", "brightness.step:down" -> {
                    int before = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1);
                    if (before < 1 || before > 255) yield "failed";
                    int target = Math.max(1, Math.min(255, before + (step.direction().equals("up") ? 32 : -32)));
                    String mode = write(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, allowed);
                    yield mode.equals("done") ? write(resolver, Settings.System.SCREEN_BRIGHTNESS, target, allowed) : mode;
                }
                default -> "denied";
            };
        } catch (SecurityException denied) {
            return "denied";
        } catch (RuntimeException failed) {
            return "unknown";
        }
    }

    private static String write(ContentResolver resolver, String key, int value, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return "denied";
        if (!Settings.System.putInt(resolver, key, value)) return "failed";
        return Settings.System.getInt(resolver, key, -1) == value ? "done" : "failed";
    }
}
