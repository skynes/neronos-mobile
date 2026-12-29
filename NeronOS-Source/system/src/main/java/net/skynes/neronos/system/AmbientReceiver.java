package net.skynes.neronos.system;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;
import android.provider.Settings;
import net.skynes.neronos.bridge.NeronAmbient;

public final class AmbientReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent event) {
        if (!NeronSystemService.isRomPair(context) || !context.getSystemService(UserManager.class).isSystemUser()) return;
        String state = event.getStringExtra("state");
        if (state == null || state.length() > 20) return;
        long now = System.currentTimeMillis();
        try {
            if (state.equals("weather")) {
                long time = event.getLongExtra("time", 0);
                int degrees = event.getIntExtra("degrees", 100);
                if (time != 0 && (time > now || now - time >= 5400000 || degrees < -90 || degrees > 65)) return;
                Settings.Secure.putString(context.getContentResolver(), NeronAmbient.WEATHER,
                        time == 0 ? null : time + "/" + degrees);
                return;
            }
            if (state.equals("working")) {
                int step = event.getIntExtra("step", 0), total = event.getIntExtra("total", 0);
                if (step < 1 || step > total || total > 16) return;
                state += ":" + step + ":" + total;
            } else if (!state.matches("idle|done|waiting|error|paused")) return;
            long until = now + (state.equals("done") ? 60000 : 300000);
            Settings.Secure.putString(context.getContentResolver(), NeronAmbient.STATE, until + "/" + state);
        } catch (SecurityException unavailable) {
            return;
        }
    }
}
